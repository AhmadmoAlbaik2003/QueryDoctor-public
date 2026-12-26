# Start here

Thank you for helping. You look at 44 short SQL statements and decide which problems each one has.
Plan about two to three hours; you can stop and go on later.

**Please do not try QueryDoctor, look at its output, or talk with the other reviewer about the
statements before you have handed in your sheet.** Otherwise your labels cannot be used.

You need Windows, [Docker Desktop](https://www.docker.com/products/docker-desktop/) (running) and an
internet connection for the first start.

1. Open this folder in a terminal: in Explorer, type `powershell` in the address bar and press Enter.
2. Start the database. The first time takes a few minutes:
   ```powershell
   .\setup.cmd
   ```
3. Read [LABELING.md](LABELING.md). It explains the eight problems.
4. Look at a statement and its plan:
   ```powershell
   .\show.cmd S01
   ```
5. Open `my-labels.csv` in Excel and write `1` (has the problem) or `0` (does not) in every cell of that
   row. A statement can have several problems or none. If you are unsure, decide and add a note.
6. After the last statement, save and close the file, then check it:
   ```powershell
   .\check.cmd
   ```
   It says what is missing, or writes the file to send to the author.

To run SQL of your own: `docker exec -it qd-reviewer psql -U qd_reader -d qd_eval`

When you are done, `docker compose down -v` in this folder removes the database.
