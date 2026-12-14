using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Notes.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddIdeaSuggestions : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "Suggestions",
                table: "ideas_idea",
                type: "TEXT",
                nullable: true);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "Suggestions",
                table: "ideas_idea");
        }
    }
}
