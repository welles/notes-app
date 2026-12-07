using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Notes.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class RemoveShoppingEmoji : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            // SQLite drops a plain column in place: EF's DropColumn would rebuild the tables outside a transaction.
            migrationBuilder.Sql("ALTER TABLE shopping_product DROP COLUMN Emoji;");
            migrationBuilder.Sql("ALTER TABLE shopping_item DROP COLUMN Emoji;");
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "Emoji",
                table: "shopping_product",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<string>(
                name: "Emoji",
                table: "shopping_item",
                type: "TEXT",
                nullable: true);
        }
    }
}
