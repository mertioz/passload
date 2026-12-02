namespace Passload.Core;

public static class ProjectLicense
{
    public static string Read()
    {
        var assembly = typeof(ProjectLicense).Assembly;
        using var notice = new StreamReader(assembly.GetManifestResourceStream("Passload.NOTICE")!);
        using var license = new StreamReader(assembly.GetManifestResourceStream("Passload.LICENSE")!);
        return notice.ReadToEnd().TrimEnd() + "\n\n" + license.ReadToEnd().Trim();
    }
}
