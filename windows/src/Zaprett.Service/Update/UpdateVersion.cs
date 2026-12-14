using System.Globalization;
using System.Text.RegularExpressions;

namespace Zaprett.Service.Update;

/// <summary>
/// MAJOR.MINOR.PATCH[-suffix] of update.json and of the installed program, compared like SemVer: the numbers first, then
/// a version with a suffix (a pre-release, "0.2.0-beta.1") is older than the same numbers without one, and two suffixes
/// compare by their dot-separated parts (numeric parts as numbers, numeric lower than text). The installed program
/// reports three numbers (its assembly version); MSI product versions have no suffix.
/// </summary>
public sealed partial record UpdateVersion(int Major, int Minor, int Patch, string? Suffix) : IComparable<UpdateVersion>
{
    [GeneratedRegex(@"^(\d{1,5})\.(\d{1,5})\.(\d{1,5})(?:-([0-9A-Za-z.]{1,32}))?$", RegexOptions.CultureInvariant)]
    private static partial Regex Pattern();

    public static bool TryParse(string? text, out UpdateVersion version)
    {
        version = new UpdateVersion(0, 0, 0, null);
        var m = Pattern().Match(text?.Trim() ?? "");
        if (!m.Success)
            return false;
        var suffix = m.Groups[4].Success ? m.Groups[4].Value : null;
        if (suffix != null && suffix.Split('.').Any(p => p.Length == 0))
            return false;
        version = new UpdateVersion(int.Parse(m.Groups[1].Value, CultureInfo.InvariantCulture),
            int.Parse(m.Groups[2].Value, CultureInfo.InvariantCulture), int.Parse(m.Groups[3].Value, CultureInfo.InvariantCulture), suffix);
        return true;
    }

    public static UpdateVersion Parse(string text) =>
        TryParse(text, out var v) ? v : throw new FormatException($"'{text}' is not MAJOR.MINOR.PATCH[-suffix]");

    /// <summary>The three numbers only (the MSI ProductVersion and the folder of the package cache).</summary>
    public string Numbers => string.Create(CultureInfo.InvariantCulture, $"{Major}.{Minor}.{Patch}");

    public override string ToString() => Suffix == null ? Numbers : Numbers + "-" + Suffix;

    public int CompareTo(UpdateVersion? other)
    {
        if (other is null)
            return 1;
        int c = Major.CompareTo(other.Major);
        if (c == 0)
            c = Minor.CompareTo(other.Minor);
        if (c == 0)
            c = Patch.CompareTo(other.Patch);
        if (c != 0)
            return c;
        if (Suffix == null || other.Suffix == null)
            return Suffix == null ? (other.Suffix == null ? 0 : 1) : -1;
        var a = Suffix.Split('.');
        var b = other.Suffix.Split('.');
        for (int i = 0; i < Math.Min(a.Length, b.Length); i++)
        {
            bool an = long.TryParse(a[i], NumberStyles.None, CultureInfo.InvariantCulture, out var ai);
            bool bn = long.TryParse(b[i], NumberStyles.None, CultureInfo.InvariantCulture, out var bi);
            int p = an && bn ? ai.CompareTo(bi) : an ? -1 : bn ? 1 : string.CompareOrdinal(a[i], b[i]);
            if (p != 0)
                return Math.Sign(p);
        }
        return a.Length.CompareTo(b.Length);
    }

    public static bool operator <(UpdateVersion a, UpdateVersion b) => a.CompareTo(b) < 0;
    public static bool operator >(UpdateVersion a, UpdateVersion b) => a.CompareTo(b) > 0;
    public static bool operator <=(UpdateVersion a, UpdateVersion b) => a.CompareTo(b) <= 0;
    public static bool operator >=(UpdateVersion a, UpdateVersion b) => a.CompareTo(b) >= 0;
}
