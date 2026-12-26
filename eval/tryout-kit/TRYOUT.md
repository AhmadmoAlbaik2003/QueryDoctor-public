# Try QueryDoctor (about 20 minutes)

QueryDoctor is an extension for VS Code. It looks at a slow PostgreSQL query and suggests indexes.
If you also label the statements for RQ1, **hand in your labels first**. We test the program, not you: whatever is unclear is a result.

You need Windows, VS Code, Docker Desktop (running), and the review database: unpack `reviewer-kit.zip`, open a
terminal in that folder and run `.\setup.cmd`. The first time takes a few minutes. You need nothing else from that kit.
Java is not needed. Before you start, note whether this computer has it: open a terminal and type
`java -version`.

## Set it up

1. In VS Code: Extensions, the `...` menu, **Install from VSIX...**, choose `querydoctor-win32-x64.vsix`.
2. Open `query.sql`. Press F1 and run **QueryDoctor: Add Connection...** two times:

   | | First | Second |
   |---|---|---|
   | Host, port | `localhost`, `5434` | the same |
   | Database | `qd_small` | `qd_plain` |
   | User, password | `qd_reader`, `dev-reader` | the same |
   | Schema | `public` | the same |
   | Name | `First` | `Second` |

## Use it

Answer from what you see on the screen. Please do not ask the author; write "not found" instead.

1. Click the connection name at the bottom right and choose **First**. Press F1 and run
   **QueryDoctor: Analyze Query**.
   - a. What is slow about this query, according to the report?
   - b. Which index would you create first?
   - c. What is the evidence that it helps? Was a real index built for that?
2. Choose **Second** and analyze again.
   - a. Were the suggested indexes tested?
   - b. If not, why not?
   - c. What does the report say about how much they would help?
3. How easy was the report to understand, from 1 (very hard) to 5 (very easy)?
4. What was unclear, or what did you miss?

Also send: did it work without Java on this computer, and any error message you saw.
