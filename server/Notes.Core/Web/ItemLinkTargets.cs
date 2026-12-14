namespace Notes.Core.Web;

/// <summary>An item a link points to, as another module shows it: title, icon (SVG markup) and whether it is done.</summary>
public sealed record LinkedItem(ItemLink Link, string Title, string? Icon, bool Done);

/// <summary>A module that can say what its links (<see cref="ItemLink"/> of <see cref="Kind"/>) point to.</summary>
public interface IItemLinkTarget
{
    string Kind { get; }

    /// <summary>The entity type behind the links: a change of one may change what a link shows.</summary>
    string EntityType { get; }

    /// <summary>The item, or null if it does not exist (any more).</summary>
    Task<LinkedItem?> FindAsync(Guid id, CancellationToken ct = default);
}

/// <summary>Resolves links into other modules, so a module never depends on another one.</summary>
public sealed class ItemLinkTargets(IEnumerable<IItemLinkTarget> targets)
{
    private readonly IReadOnlyDictionary<string, IItemLinkTarget> _byKind = targets.ToDictionary(t => t.Kind);

    /// <summary>Entity types whose changes may change what links show.</summary>
    public IReadOnlySet<string> EntityTypes => _byKind.Values.Select(t => t.EntityType).ToHashSet();

    /// <summary>The items <paramref name="links"/> point to (in order) that some module knows; missing ones are left out.</summary>
    public async Task<IReadOnlyList<LinkedItem>> FindAsync(IEnumerable<ItemLink> links, CancellationToken ct = default)
    {
        var found = new List<LinkedItem>();
        foreach (var link in links)
            if (_byKind.TryGetValue(link.Kind, out var target) && await target.FindAsync(link.Id, ct) is { } item) found.Add(item);
        return found;
    }
}
