using MediaBrowser.Model.Plugins;

namespace Jellyfin.Plugin.Romeserver.Configuration;

/// <summary>Einstellungen des Romeserver-Plugins.</summary>
public class PluginConfiguration : BasePluginConfiguration
{
    /// <summary>Erweiterung in die Weboberfläche einbinden (aus: nur ausliefern, z. B. zum Vergleichen).</summary>
    public bool Inject { get; set; } = true;
}
