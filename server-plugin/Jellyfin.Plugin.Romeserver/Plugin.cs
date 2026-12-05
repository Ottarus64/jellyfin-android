using Jellyfin.Plugin.Romeserver.Configuration;
using MediaBrowser.Common.Configuration;
using MediaBrowser.Common.Plugins;
using MediaBrowser.Model.Plugins;
using MediaBrowser.Model.Serialization;

namespace Jellyfin.Plugin.Romeserver;

/// <summary>
/// Romeserver: liefert die Romeserver-Erweiterung (romeserver-extras.min.js) als eigene Datei unter /Romeserver/extras.js aus
/// und bindet sie in jede Seite der Weboberfläche ein. Die Datei wird auf der Einstellungsseite des Plugins hochgeladen;
/// Browser und App speichern sie dauerhaft zwischen (neue Version → neue Adresse).
/// </summary>
public class Plugin : BasePlugin<PluginConfiguration>, IHasWebPages
{
    public const string PluginGuid = "5f368216-7ab5-4144-b0d2-06bac2327cf1";

    public Plugin(IApplicationPaths applicationPaths, IXmlSerializer xmlSerializer)
        : base(applicationPaths, xmlSerializer)
    {
        Instance = this;
    }

    public static Plugin? Instance { get; private set; }

    public override string Name => "Romeserver";

    public override Guid Id => Guid.Parse(PluginGuid);

    public override string Description => "Liefert die Romeserver-Erweiterung aus und bindet sie in die Weboberfläche ein.";

    public IEnumerable<PluginPageInfo> GetPages()
    {
        return new[]
        {
            new PluginPageInfo
            {
                Name = Name,
                DisplayName = "Romeserver",
                EnableInMainMenu = true,
                MenuIcon = "palette",
                EmbeddedResourcePath = $"{GetType().Namespace}.Configuration.configPage.html",
            },
        };
    }
}
