using System.IO.Compression;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using MediaBrowser.Common.Configuration;
using Microsoft.Extensions.Logging;

namespace Jellyfin.Plugin.Romeserver.Services;

/// <summary>
/// Hält die hochgeladene Romeserver-Erweiterung: auf der Platte unter &lt;Datenordner&gt;/romeserver/extras.js (übersteht
/// Updates des Plugins) und im Speicher – einmal als Text, einmal gezippt, dazu ein Fingerabdruck für die Adresse.
/// </summary>
public sealed class ExtrasStore
{
    private const int MinBytes = 1024;
    private const int MaxBytes = 16 * 1024 * 1024;
    private static readonly Regex VersionRx = new(@"\bv:\s*[""'](\d+\.\d+\.\d+)[""']\s*,\s*build:\s*(\d+)", RegexOptions.Compiled);

    private readonly string _dir;
    private readonly ILogger<ExtrasStore> _logger;
    private readonly object _lock = new();
    private Extras? _current;
    private bool _loaded;

    public ExtrasStore(IApplicationPaths paths, ILogger<ExtrasStore> logger)
    {
        _dir = Path.Combine(paths.DataPath, "romeserver");
        _logger = logger;
    }

    /// <summary>Eine Fassung der Erweiterung.</summary>
    public sealed record Extras(byte[] Plain, byte[] Gzip, string Hash, string Version, int Build, DateTime Uploaded);

    private string FilePath => Path.Combine(_dir, "extras.js");

    /// <summary>Die aktuelle Fassung (null: noch keine hochgeladen).</summary>
    public Extras? Current
    {
        get
        {
            lock (_lock)
            {
                if (!_loaded)
                {
                    _loaded = true;
                    try
                    {
                        if (File.Exists(FilePath))
                        {
                            _current = Make(File.ReadAllBytes(FilePath), File.GetLastWriteTimeUtc(FilePath));
                            _logger.LogInformation("Romeserver: Erweiterung {Version} (Build {Build}) geladen", _current.Version, _current.Build);
                        }
                    }
                    catch (Exception e)
                    {
                        _logger.LogError(e, "Romeserver: Erweiterung konnte nicht geladen werden");
                    }
                }

                return _current;
            }
        }
    }

    /// <summary>Neue Fassung speichern. Wirft <see cref="InvalidDataException"/>, wenn es nicht die Romeserver-Erweiterung ist.</summary>
    public Extras Save(byte[] data)
    {
        if (data.Length < MinBytes || data.Length > MaxBytes)
        {
            throw new InvalidDataException("Die Datei hat nicht die erwartete Größe.");
        }

        var extras = Make(data, DateTime.UtcNow);
        lock (_lock)
        {
            Directory.CreateDirectory(_dir);
            var tmp = FilePath + ".neu";
            File.WriteAllBytes(tmp, extras.Plain);
            File.Move(tmp, FilePath, overwrite: true);
            _current = extras;
            _loaded = true;
        }

        _logger.LogInformation("Romeserver: Erweiterung {Version} (Build {Build}) hochgeladen", extras.Version, extras.Build);
        return extras;
    }

    /// <summary>Erweiterung entfernen (dann wird nichts mehr eingebunden).</summary>
    public void Remove()
    {
        lock (_lock)
        {
            if (File.Exists(FilePath))
            {
                File.Delete(FilePath);
            }

            _current = null;
            _loaded = true;
        }
    }

    private static Extras Make(byte[] data, DateTime uploaded)
    {
        // UTF-8-Kennung am Anfang weg (manche Editoren setzen sie)
        if (data.Length >= 3 && data[0] == 0xEF && data[1] == 0xBB && data[2] == 0xBF)
        {
            data = data[3..];
        }

        var text = Encoding.UTF8.GetString(data);
        if (!text.Contains("__rsExtras", StringComparison.Ordinal))
        {
            throw new InvalidDataException("Das ist nicht die Romeserver-Erweiterung (romeserver-extras.min.js).");
        }

        var m = VersionRx.Match(text);
        var version = m.Success ? m.Groups[1].Value : "?";
        var build = m.Success && int.TryParse(m.Groups[2].Value, out var b) ? b : 0;
        var hash = Convert.ToHexString(SHA256.HashData(data))[..16].ToLowerInvariant();

        using var gz = new MemoryStream();
        using (var z = new GZipStream(gz, CompressionLevel.SmallestSize, leaveOpen: true))
        {
            z.Write(data, 0, data.Length);
        }

        return new Extras(data, gz.ToArray(), hash, version, build, uploaded);
    }
}
