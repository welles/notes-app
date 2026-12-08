using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Notes.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddTaskInput : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<string>(
                name: "Input",
                table: "tasks_task",
                type: "TEXT",
                nullable: true);

            migrationBuilder.AddColumn<bool>(
                name: "InputPending",
                table: "tasks_task",
                type: "INTEGER",
                nullable: false,
                defaultValue: false);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "Input",
                table: "tasks_task");

            migrationBuilder.DropColumn(
                name: "InputPending",
                table: "tasks_task");
        }
    }
}
