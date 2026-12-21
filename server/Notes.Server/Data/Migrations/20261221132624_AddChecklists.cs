using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Notes.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddChecklists : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "checklists_context",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    ModifiedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    DeletedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    Version = table.Column<long>(type: "INTEGER", nullable: false),
                    ExtraJson = table.Column<string>(type: "TEXT", nullable: true),
                    Name = table.Column<string>(type: "TEXT", nullable: false),
                    Color = table.Column<string>(type: "TEXT", nullable: true),
                    Position = table.Column<double>(type: "REAL", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_checklists_context", x => x.Id);
                });

            migrationBuilder.CreateTable(
                name: "checklists_item",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    TemplateId = table.Column<Guid>(type: "TEXT", nullable: true),
                    RunId = table.Column<Guid>(type: "TEXT", nullable: true),
                    SectionId = table.Column<Guid>(type: "TEXT", nullable: true),
                    TemplateItemId = table.Column<Guid>(type: "TEXT", nullable: true),
                    Title = table.Column<string>(type: "TEXT", nullable: false),
                    Note = table.Column<string>(type: "TEXT", nullable: true),
                    Position = table.Column<double>(type: "REAL", nullable: false),
                    State = table.Column<string>(type: "TEXT", nullable: true),
                    CheckedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    ModifiedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    DeletedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    Version = table.Column<long>(type: "INTEGER", nullable: false),
                    ExtraJson = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_checklists_item", x => x.Id);
                });

            migrationBuilder.CreateTable(
                name: "checklists_run",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    TemplateId = table.Column<Guid>(type: "TEXT", nullable: true),
                    Title = table.Column<string>(type: "TEXT", nullable: false),
                    Icon = table.Column<string>(type: "TEXT", nullable: true),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    ModifiedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    DeletedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    Version = table.Column<long>(type: "INTEGER", nullable: false),
                    ExtraJson = table.Column<string>(type: "TEXT", nullable: true),
                    ContextId = table.Column<Guid>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_checklists_run", x => x.Id);
                });

            migrationBuilder.CreateTable(
                name: "checklists_section",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    TemplateId = table.Column<Guid>(type: "TEXT", nullable: true),
                    RunId = table.Column<Guid>(type: "TEXT", nullable: true),
                    TemplateSectionId = table.Column<Guid>(type: "TEXT", nullable: true),
                    Title = table.Column<string>(type: "TEXT", nullable: false),
                    Position = table.Column<double>(type: "REAL", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    ModifiedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    DeletedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    Version = table.Column<long>(type: "INTEGER", nullable: false),
                    ExtraJson = table.Column<string>(type: "TEXT", nullable: true)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_checklists_section", x => x.Id);
                });

            migrationBuilder.CreateTable(
                name: "checklists_template",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    Title = table.Column<string>(type: "TEXT", nullable: false),
                    Icon = table.Column<string>(type: "TEXT", nullable: true),
                    Position = table.Column<double>(type: "REAL", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    ModifiedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    DeletedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    Version = table.Column<long>(type: "INTEGER", nullable: false),
                    ExtraJson = table.Column<string>(type: "TEXT", nullable: true),
                    ContextId = table.Column<Guid>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_checklists_template", x => x.Id);
                });

            migrationBuilder.InsertData(
                table: "checklists_context",
                columns: new[] { "Id", "Color", "CreatedAt", "DeletedAt", "ExtraJson", "ModifiedAt", "Name", "Position", "Version" },
                values: new object[] { new Guid("019a0000-0000-7000-8000-000000000301"), null, new DateTime(2026, 1, 1, 0, 0, 0, 0, DateTimeKind.Utc), null, null, new DateTime(2026, 1, 1, 0, 0, 0, 0, DateTimeKind.Utc), "Privat", 0.0, 0L });

            migrationBuilder.CreateIndex(
                name: "IX_checklists_context_Version",
                table: "checklists_context",
                column: "Version");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_item_RunId",
                table: "checklists_item",
                column: "RunId");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_item_TemplateId",
                table: "checklists_item",
                column: "TemplateId");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_item_Version",
                table: "checklists_item",
                column: "Version");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_run_ContextId_DeletedAt",
                table: "checklists_run",
                columns: new[] { "ContextId", "DeletedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_checklists_run_Version",
                table: "checklists_run",
                column: "Version");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_section_RunId",
                table: "checklists_section",
                column: "RunId");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_section_TemplateId",
                table: "checklists_section",
                column: "TemplateId");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_section_Version",
                table: "checklists_section",
                column: "Version");

            migrationBuilder.CreateIndex(
                name: "IX_checklists_template_ContextId_DeletedAt",
                table: "checklists_template",
                columns: new[] { "ContextId", "DeletedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_checklists_template_Version",
                table: "checklists_template",
                column: "Version");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "checklists_context");

            migrationBuilder.DropTable(
                name: "checklists_item");

            migrationBuilder.DropTable(
                name: "checklists_run");

            migrationBuilder.DropTable(
                name: "checklists_section");

            migrationBuilder.DropTable(
                name: "checklists_template");
        }
    }
}
