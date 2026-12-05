using Jellyfin.Plugin.Romeserver.Services;
using MediaBrowser.Controller;
using MediaBrowser.Controller.Plugins;
using Microsoft.AspNetCore.Hosting;
using Microsoft.Extensions.DependencyInjection;

namespace Jellyfin.Plugin.Romeserver;

/// <summary>Dienste des Plugins anmelden.</summary>
public class PluginServiceRegistrator : IPluginServiceRegistrator
{
    public void RegisterServices(IServiceCollection serviceCollection, IServerApplicationHost applicationHost)
    {
        serviceCollection.AddSingleton<ExtrasStore>();
        // bindet die Erweiterung beim Ausliefern der Seite ein (Standard-ASP.NET, schreibt nichts auf die Platte)
        serviceCollection.AddSingleton<IStartupFilter, InjectionStartupFilter>();
    }
}
