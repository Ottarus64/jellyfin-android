using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;

namespace Jellyfin.Plugin.Romeserver.Services;

/// <summary>
/// Bindet die Romeserver-Erweiterung beim Ausliefern der Weboberfläche (index.html) ein – über Standard-ASP.NET, ohne
/// etwas auf die Platte zu schreiben (in Docker sonst oft ohne Schreibrecht). Im Kopf der Seite ein Vorab-Laden (der
/// Browser holt die Datei, während er die Seite liest), vor dem Ende der Seite das Skript selbst – an derselben Stelle,
/// an der es bisher der JS Injector einsetzte. Die Adresse trägt den Fingerabdruck der Fassung: neue Fassung → neue
/// Adresse, sonst kommt die Datei dauerhaft aus dem Zwischenspeicher.
/// Vorsichtig: nur die Startseite der Weboberfläche, nur GET, bei jedem Fehler die Seite unverändert.
/// </summary>
public sealed class InjectionStartupFilter : IStartupFilter
{
    private const string Marker = "<!-- Romeserver -->";
    private readonly ExtrasStore _store;
    private readonly ILogger<InjectionStartupFilter> _logger;
    private int _loggedOnce;

    public InjectionStartupFilter(ExtrasStore store, ILogger<InjectionStartupFilter> logger)
    {
        _store = store;
        _logger = logger;
    }

    public Action<IApplicationBuilder> Configure(Action<IApplicationBuilder> next)
    {
        return app =>
        {
            app.Use(InvokeAsync);
            next(app);
        };
    }

    private async Task InvokeAsync(HttpContext context, Func<Task> next)
    {
        var path = context.Request.Path.Value;
        if (!IsIndexRequest(path) || !HttpMethods.IsGet(context.Request.Method))
        {
            await next().ConfigureAwait(false);
            return;
        }

        var extras = Plugin.Instance?.Configuration.Inject == false ? null : _store.Current;
        if (extras == null)
        {
            await next().ConfigureAwait(false);
            return;
        }

        // vollständige, ungezippte Antwort zum Umschreiben
        context.Request.Headers.Remove("Accept-Encoding");
        context.Request.Headers.Remove("Range");
        context.Request.Headers.Remove("If-Range");
        context.Request.Headers.Remove("If-None-Match");
        context.Request.Headers.Remove("If-Modified-Since");

        var original = context.Response.Body;
        using var buffer = new MemoryStream();
        context.Response.Body = buffer;
        try
        {
            await next().ConfigureAwait(false);
        }
        catch
        {
            context.Response.Body = original;
            throw;
        }

        context.Response.Body = original;
        buffer.Seek(0, SeekOrigin.Begin);

        var isHtml = context.Response.StatusCode == 200
            && (context.Response.ContentType?.Contains("text/html", StringComparison.OrdinalIgnoreCase) ?? false);
        if (!isHtml)
        {
            await buffer.CopyToAsync(original).ConfigureAwait(false);
            return;
        }

        string html;
        using (var reader = new StreamReader(buffer, Encoding.UTF8, true, 1024, leaveOpen: true))
        {
            html = await reader.ReadToEndAsync().ConfigureAwait(false);
        }

        try
        {
            if (!html.Contains(Marker, StringComparison.Ordinal))
            {
                var src = BasePrefix(path!) + "/Romeserver/extras.js?v=" + extras.Hash;
                var headEnd = html.IndexOf("</head>", StringComparison.OrdinalIgnoreCase);
                if (headEnd >= 0)
                {
                    html = html.Insert(headEnd, Marker + "<link rel=\"preload\" as=\"script\" href=\"" + src + "\">");
                }

                var bodyEnd = html.LastIndexOf("</body>", StringComparison.OrdinalIgnoreCase);
                if (bodyEnd >= 0)
                {
                    html = html.Insert(bodyEnd, Marker + "<script src=\"" + src + "\"></script>\n");
                    if (Interlocked.Exchange(ref _loggedOnce, 1) == 0)
                    {
                        _logger.LogInformation("Romeserver: Erweiterung {Version} wird in die Weboberfläche eingebunden", extras.Version);
                    }
                }
            }
        }
        catch (Exception e)
        {
            _logger.LogWarning(e, "Romeserver: Einbinden gescheitert – Seite unverändert");
        }

        var bytes = Encoding.UTF8.GetBytes(html);
        context.Response.ContentType = "text/html; charset=utf-8";
        context.Response.ContentLength = bytes.Length;
        context.Response.Headers.Remove("ETag");
        context.Response.Headers.Remove("Last-Modified");
        context.Response.Headers.Remove("Accept-Ranges");
        // die Seite selbst nie aus einem alten Zwischenspeicher – sonst zeigte sie nach einem Update noch die alte Adresse
        context.Response.Headers["Cache-Control"] = "no-cache";
        await original.WriteAsync(bytes).ConfigureAwait(false);
    }

    // /web, /web/, /web/index.html – auch unter einem Basispfad (z. B. /jellyfin/web/)
    private static bool IsIndexRequest(string? path)
    {
        if (string.IsNullOrEmpty(path))
        {
            return false;
        }

        return path.EndsWith("/web/index.html", StringComparison.OrdinalIgnoreCase)
            || path.EndsWith("/web/", StringComparison.OrdinalIgnoreCase)
            || path.EndsWith("/web", StringComparison.OrdinalIgnoreCase);
    }

    private static string BasePrefix(string path)
    {
        var i = path.LastIndexOf("/web", StringComparison.OrdinalIgnoreCase);
        return i > 0 ? path[..i] : string.Empty;
    }
}
