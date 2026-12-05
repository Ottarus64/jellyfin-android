using System.Security.Claims;
using Jellyfin.Plugin.Romeserver.Services;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Mvc;

namespace Jellyfin.Plugin.Romeserver.Controllers;

/// <summary>Romeserver: Erweiterung ausliefern (für alle, auch die Anmeldeseite) und hochladen (nur Verwaltung).</summary>
[ApiController]
[Route("Romeserver")]
public class RomeserverController : ControllerBase
{
    private const int MaxUpload = 16 * 1024 * 1024;
    private readonly ExtrasStore _store;

    public RomeserverController(ExtrasStore store)
    {
        _store = store;
    }

    /// <summary>
    /// Die Erweiterung. Mit dem passenden Fingerabdruck (?v=) darf der Browser sie für immer behalten; gezippt, wenn er das
    /// versteht (~250 statt ~870 KB).
    /// </summary>
    [HttpGet("extras.js")]
    [AllowAnonymous]
    public IActionResult GetExtras([FromQuery] string? v)
    {
        var extras = _store.Current;
        if (extras == null)
        {
            return NotFound();
        }

        var etag = "\"" + extras.Hash + "\"";
        Response.Headers["ETag"] = etag;
        Response.Headers["Vary"] = "Accept-Encoding";
        Response.Headers["Cache-Control"] = string.Equals(v, extras.Hash, StringComparison.OrdinalIgnoreCase)
            ? "public, max-age=31536000, immutable"
            : "no-cache";
        if (Request.Headers.IfNoneMatch.ToString().Contains(extras.Hash, StringComparison.Ordinal))
        {
            return StatusCode(StatusCodes.Status304NotModified);
        }

        if (Request.Headers.AcceptEncoding.ToString().Contains("gzip", StringComparison.OrdinalIgnoreCase))
        {
            Response.Headers["Content-Encoding"] = "gzip";
            return File(extras.Gzip, "application/javascript; charset=utf-8");
        }

        return File(extras.Plain, "application/javascript; charset=utf-8");
    }

    /// <summary>Welche Fassung liegt bereit?</summary>
    [HttpGet("info")]
    [AllowAnonymous]
    public IActionResult GetInfo() => Ok(Info());

    /// <summary>Neue Fassung hochladen (Inhalt der Anfrage: die Datei romeserver-extras.min.js).</summary>
    [HttpPost("extras")]
    [Authorize]
    [RequestSizeLimit(MaxUpload)]
    public async Task<IActionResult> Upload()
    {
        if (!IsAdmin())
        {
            return StatusCode(StatusCodes.Status403Forbidden, new { error = "Nur für die Verwaltung." });
        }

        using var ms = new MemoryStream();
        await Request.Body.CopyToAsync(ms).ConfigureAwait(false);
        try
        {
            _store.Save(ms.ToArray());
        }
        catch (InvalidDataException e)
        {
            return BadRequest(new { error = e.Message });
        }

        return Ok(Info());
    }

    /// <summary>Erweiterung entfernen (dann wird nichts mehr eingebunden).</summary>
    [HttpDelete("extras")]
    [Authorize]
    public IActionResult Remove()
    {
        if (!IsAdmin())
        {
            return StatusCode(StatusCodes.Status403Forbidden, new { error = "Nur für die Verwaltung." });
        }

        _store.Remove();
        return Ok(Info());
    }

    private object Info()
    {
        var extras = _store.Current;
        return new
        {
            installed = extras != null,
            version = extras?.Version,
            build = extras?.Build,
            hash = extras?.Hash,
            size = extras?.Plain.Length,
            gzipSize = extras?.Gzip.Length,
            uploaded = extras?.Uploaded,
            inject = Plugin.Instance?.Configuration.Inject ?? true,
            plugin = typeof(Plugin).Assembly.GetName().Version?.ToString(),
        };
    }

    // Jellyfin vergibt Verwaltern die Rolle „Administrator“
    private bool IsAdmin() => User.Claims.Any(c => c.Type == ClaimTypes.Role && string.Equals(c.Value, "Administrator", StringComparison.OrdinalIgnoreCase));
}
