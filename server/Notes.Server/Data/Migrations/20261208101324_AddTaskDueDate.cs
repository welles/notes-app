using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace Notes.Server.Data.Migrations
{
    /// <inheritdoc />
    public partial class AddTaskDueDate : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.AddColumn<DateOnly>(
                name: "DueDate",
                table: "tasks_task",
                type: "TEXT",
                nullable: true);

            // A day an app sent before this version was kept as an unknown field: it moves into the column (else it
            // would shadow a later "no day"). Not a real day: stays where it is.
            migrationBuilder.Sql(
                """
                UPDATE tasks_task
                SET DueDate = json_extract(ExtraJson, '$.dueDate'),
                    ExtraJson = CASE WHEN json_remove(ExtraJson, '$.dueDate') = '{}' THEN NULL ELSE json_remove(ExtraJson, '$.dueDate') END
                WHERE json_valid(ExtraJson) AND json_type(ExtraJson, '$.dueDate') = 'text'
                  AND json_extract(ExtraJson, '$.dueDate') GLOB '[0-9][0-9][0-9][0-9]-[0-1][0-9]-[0-3][0-9]'
                  AND date(json_extract(ExtraJson, '$.dueDate')) = json_extract(ExtraJson, '$.dueDate');
                """);
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropColumn(
                name: "DueDate",
                table: "tasks_task");
        }
    }
}
