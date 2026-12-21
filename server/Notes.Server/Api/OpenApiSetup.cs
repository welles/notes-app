using Microsoft.OpenApi;
using Notes.Core.Contexts;
using Notes.Core.Sync;
using Notes.Modules.Checklists;
using Notes.Modules.Ideas;
using Notes.Modules.Shopping;
using Notes.Modules.Stickies;
using Notes.Modules.Tasks;

namespace Notes.Server.Api;

public static class OpenApiSetup
{
    /// <summary>
    /// The <c>data</c> of envelopes is free-form JSON (unknown fields must survive). Its per-type shape is documented as
    /// extra component schemas named after the entity type's data record (e.g. <c>StickyData</c>).
    /// </summary>
    public static IServiceCollection AddNotesOpenApi(this IServiceCollection services) =>
        services.AddOpenApi(o =>
        {
            o.AddDocumentTransformer((doc, _, _) =>
            {
                doc.Info = new OpenApiInfo
                {
                    Title = "Notes API",
                    Version = "1",
                    Description = "Generic sync protocol of Notes. Rules: changes are additive only; unknown fields and enum values must be preserved.",
                };
                return Task.CompletedTask;
            });
            // A nested object of a data record (recurrence of tasks.task) is inlined without its property's description and
            // without null: both belong to the client contract.
            o.AddSchemaTransformer((schema, ctx, _) =>
            {
                if (schema is OpenApiSchema s && s.Type == JsonSchemaType.Object
                    && ctx.JsonPropertyInfo?.AttributeProvider is System.Reflection.PropertyInfo property
                    && DataSchemas.Any(x => x.Type == property.DeclaringType))
                {
                    if (property.GetCustomAttributes(typeof(System.ComponentModel.DescriptionAttribute), true) is [System.ComponentModel.DescriptionAttribute d, ..])
                        s.Description = d.Description;
                    if (new System.Reflection.NullabilityInfoContext().Create(property).ReadState == System.Reflection.NullabilityState.Nullable)
                        s.Type = JsonSchemaType.Object | JsonSchemaType.Null;
                }
                return Task.CompletedTask;
            });
            o.AddDocumentTransformer(async (doc, ctx, ct) =>
            {
                // Registry lookup is not possible at build-time generation without the full host, so list the data records explicitly.
                foreach (var (entityType, type) in DataSchemas)
                {
                    var schema = await ctx.GetOrCreateSchemaAsync(type, null, ct);
                    schema.Description = $"data of entity type {entityType}";
                    doc.AddComponent(type.Name, schema);
                }
            });
        });

    public static readonly IReadOnlyList<(string EntityType, Type Type)> DataSchemas =
    [
        (Context.TypeName, typeof(ContextData)),
        (Sticky.TypeName, typeof(StickyData)),
        (ShoppingItem.TypeName, typeof(ShoppingItemData)),
        (ShoppingProduct.TypeName, typeof(ShoppingProductData)),
        (ShoppingStore.TypeName, typeof(ShoppingStoreData)),
        (TaskContext.TypeName, typeof(TaskContextData)),
        (TaskItem.TypeName, typeof(TaskItemData)),
        (TaskPlace.TypeName, typeof(TaskPlaceData)),
        (IdeaContext.TypeName, typeof(IdeaContextData)),
        (Idea.TypeName, typeof(IdeaData)),
        (ChecklistContext.TypeName, typeof(ChecklistContextData)),
        (ChecklistTemplate.TypeName, typeof(ChecklistTemplateData)),
        (ChecklistRun.TypeName, typeof(ChecklistRunData)),
        (ChecklistSection.TypeName, typeof(ChecklistSectionData)),
        (ChecklistItem.TypeName, typeof(ChecklistItemData)),
        (ChecklistIcon.TypeName, typeof(ChecklistIconData)),
    ];
}
