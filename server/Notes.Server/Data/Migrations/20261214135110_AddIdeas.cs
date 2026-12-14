using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Notes.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddIdeas : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "ideas_context",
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
                    table.PrimaryKey("PK_ideas_context", x => x.Id);
                });

            migrationBuilder.CreateTable(
                name: "ideas_idea",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    Title = table.Column<string>(type: "TEXT", nullable: true),
                    Content = table.Column<string>(type: "TEXT", nullable: false),
                    State = table.Column<string>(type: "TEXT", nullable: true),
                    Icon = table.Column<string>(type: "TEXT", nullable: true),
                    TouchedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    ModifiedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    DeletedAt = table.Column<DateTime>(type: "TEXT", nullable: true),
                    Version = table.Column<long>(type: "INTEGER", nullable: false),
                    ExtraJson = table.Column<string>(type: "TEXT", nullable: true),
                    ContextId = table.Column<Guid>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_ideas_idea", x => x.Id);
                });

            migrationBuilder.CreateTable(
                name: "ideas_revision",
                columns: table => new
                {
                    Id = table.Column<Guid>(type: "TEXT", nullable: false),
                    IdeaId = table.Column<Guid>(type: "TEXT", nullable: false),
                    Seq = table.Column<int>(type: "INTEGER", nullable: false),
                    CreatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    UpdatedAt = table.Column<DateTime>(type: "TEXT", nullable: false),
                    Author = table.Column<string>(type: "TEXT", nullable: false),
                    Lost = table.Column<bool>(type: "INTEGER", nullable: false),
                    Title = table.Column<string>(type: "TEXT", nullable: true),
                    Content = table.Column<string>(type: "TEXT", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_ideas_revision", x => x.Id);
                    table.ForeignKey(
                        name: "FK_ideas_revision_ideas_idea_IdeaId",
                        column: x => x.IdeaId,
                        principalTable: "ideas_idea",
                        principalColumn: "Id",
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.InsertData(
                table: "ideas_context",
                columns: new[] { "Id", "Color", "CreatedAt", "DeletedAt", "ExtraJson", "ModifiedAt", "Name", "Position", "Version" },
                values: new object[] { new Guid("019a0000-0000-7000-8000-000000000201"), null, new DateTime(2026, 1, 1, 0, 0, 0, 0, DateTimeKind.Utc), null, null, new DateTime(2026, 1, 1, 0, 0, 0, 0, DateTimeKind.Utc), "Privat", 0.0, 0L });

            migrationBuilder.CreateIndex(
                name: "IX_ideas_context_Version",
                table: "ideas_context",
                column: "Version");

            migrationBuilder.CreateIndex(
                name: "IX_ideas_idea_ContextId_DeletedAt_TouchedAt",
                table: "ideas_idea",
                columns: new[] { "ContextId", "DeletedAt", "TouchedAt" });

            migrationBuilder.CreateIndex(
                name: "IX_ideas_idea_Version",
                table: "ideas_idea",
                column: "Version");

            migrationBuilder.CreateIndex(
                name: "IX_ideas_revision_IdeaId_Seq",
                table: "ideas_revision",
                columns: new[] { "IdeaId", "Seq" },
                unique: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "ideas_context");

            migrationBuilder.DropTable(
                name: "ideas_revision");

            migrationBuilder.DropTable(
                name: "ideas_idea");
        }
    }
}
