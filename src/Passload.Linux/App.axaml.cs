using System.IO.Pipes;
using System.Text.Json;
using System.Xml.Linq;
using Avalonia.Controls.ApplicationLifetimes;
using Avalonia.Markup.Xaml;
using Avalonia.Styling;

namespace Passload.Linux;

public partial class App : Application
{
    internal static readonly string Folder = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData, Environment.SpecialFolderOption.DoNotVerify), "passload");
    private static readonly string Instance = $"passload.desktop.{Environment.UserName}";
    private readonly CancellationTokenSource _stop = new();

    public static int Run(string[] args)
    {
        using var owner = new Mutex(false, Instance, out var first);
        if (!first)
        {
            using var pipe = new NamedPipeClientStream(".", Instance, PipeDirection.Out, PipeOptions.CurrentUserOnly);
            pipe.Connect(5000);
            using var writer = new StreamWriter(pipe);
            writer.WriteLine(JsonSerializer.Serialize(args));
            return 0;
        }
        return AppBuilder.Configure<App>().UsePlatformDetect().StartWithClassicDesktopLifetime(args);
    }

    public override void Initialize()
    {
        Apply(Settings.Load());
        AvaloniaXamlLoader.Load(this);
    }

    internal void Apply(Settings settings)
    {
        Locale.Use(settings.Language);
        foreach (var (key, value) in Locale.English.Messages)
            Resources["Text." + key] = Locale.Current.Messages.GetValueOrDefault(key, value);
        Resources["Text.Firewall"] = Locale.Current.Name == "fr-FR" ? "Ouvrir le pare-feu" : "Firewall";
        RequestedThemeVariant = settings.NightTheme ? ThemeVariant.Dark : ThemeVariant.Light;
        var name = settings.NightTheme ? "Night" : "Day";
        using var xml = typeof(App).Assembly.GetManifestResourceStream($"Passload.Linux.{name}.xaml")!;
        foreach (var item in XDocument.Load(xml).Root!.Elements())
            Resources[item.Attributes().First(a => a.Name.LocalName == "Key").Value] =
                new SolidColorBrush(Color.Parse(item.Attribute("Color")!.Value));
    }

    public override void OnFrameworkInitializationCompleted()
    {
        if (ApplicationLifetime is IClassicDesktopStyleApplicationLifetime desktop)
        {
            var window = new MainWindow();
            desktop.MainWindow = window;
            window.Opened += InitialOpen;
            void InitialOpen(object? sender, EventArgs e)
            {
                window.Opened -= InitialOpen;
                window.ActivateArgs(desktop.Args ?? []);
            }
            _ = ListenAsync(window);
            desktop.Exit += (_, _) => _stop.Cancel();
        }
        base.OnFrameworkInitializationCompleted();
    }

    private async Task ListenAsync(MainWindow window)
    {
        while (!_stop.IsCancellationRequested)
        {
            try
            {
                using var server = new NamedPipeServerStream(Instance, PipeDirection.In, 1, PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
                await server.WaitForConnectionAsync(_stop.Token);
                using var reader = new StreamReader(server);
                using var deadline = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
                deadline.CancelAfter(3000);
                if (await reader.ReadLineAsync(deadline.Token) is { } line && JsonSerializer.Deserialize<string[]>(line) is { } args)
                    Dispatcher.UIThread.Post(() => { if (args.FirstOrDefault() == "--desktop") window.ActivateArgs(args); });
            }
            catch (Exception ex) when (ex is IOException or OperationCanceledException or JsonException) { }
        }
    }
}

internal record Settings(int Port = 47831, string Manual = "", string? PublicHost = null,
    string? Language = null, bool DeviceStartup = true, bool NightTheme = false)
{
    static string FilePath => Path.Combine(App.Folder, "settings.json");
    public static Settings Load()
    {
        try
        {
            if (JsonSerializer.Deserialize<Settings>(File.ReadAllText(FilePath)) is { Port: >= 1024 and <= 65535 } value)
                return value;
        }
        catch (Exception ex) when (ex is JsonException or IOException or UnauthorizedAccessException) { }
        return new();
    }

    public void Write()
    {
        Directory.CreateDirectory(App.Folder);
        var temp = FilePath + ".tmp";
        File.WriteAllText(temp, JsonSerializer.Serialize(this));
        File.Move(temp, FilePath, true);
    }
}
