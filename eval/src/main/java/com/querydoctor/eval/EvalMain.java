package com.querydoctor.eval;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.NoSuchFileException;
import java.util.logging.LogManager;

/**
 * The evaluation of Section 3.10, run from the project folder:
 * {@code java -jar eval/target/querydoctor-eval.jar COMMAND ...}.
 */
public final class EvalMain {

    private static final String USAGE = """
            Usage: java -jar querydoctor-eval.jar COMMAND [options]

              rq1-collect --statements DIR --database NAME --user NAME [--host H] [--port N] --out FILE
                  Runs every rule on each statement, on the estimated and on a measured plan.
                  The measured plan RUNS each statement. Password from QUERYDOCTOR_PASSWORD.
              rq1-score --findings FILE --labels SHEET [SHEET2] [--agreed SHEET] --out DIR
                  With two sheets: Cohen's kappa, and the cells where they differ. The reference is
                  --agreed, else the sheets when they agree, else the only sheet. Writes CSV files.
              rq2 --statements DIR --database NAME --user NAME [--host H] [--port N] --out DIR
                  Full search (keys up to width 3), single-column keys and the beam search for
                  beta 2, 4, 8 and P 3, 5, 10, each tested with HypoPG. Writes rq2-results.csv and
                  rq2-summary.csv.
              rq3 --statements DIR --database NAME --user NAME --benchmark ID [--runs N] [--host H]
                  [--port N] --out DIR
                  Builds every recommended index as a real index on the benchmark database and times
                  it (30 alternating runs by default). Writes rq3-results.csv and rq3-summary.csv.
              compare --statements DIR --advice FILE --database NAME --user NAME --benchmark ID [--runs N]
                  [--host H] [--port N] --out DIR
                  Compares the first suggestion with the advice of other tools (eval/rivals), estimated and
                  timed with real indexes. --runs 0 only estimates.
              tpch-load --database NAME --user NAME [--scale N] [--host H] [--port N]
                  Fills the empty tables of eval/tpch/schema.sql with TPC-H data (scale factor 1 by default).
            Exit code: 0 done, 1 failed, 2 wrong usage.
            """;

    private EvalMain() {
    }

    public static void main(String[] args) {
        LogManager.getLogManager().reset();
        System.exit(run(args, System.getenv("QUERYDOCTOR_PASSWORD"), System.out, System.err));
    }

    static int run(String[] args, String password, PrintStream out, PrintStream err) {
        try {
            if (args.length == 0) {
                throw new IllegalArgumentException("A command is missing.");
            }
            Options options = Options.parse(args);
            return switch (args[0]) {
                case "rq1-collect" -> Rq1Commands.collect(options, password, out);
                case "rq1-score" -> Rq1Commands.score(options, out, err);
                case "rq2" -> Rq2Command.run(options, password, out);
                case "rq3" -> Rq3Command.run(options, password, out);
                case "compare" -> CompareCommand.run(options, password, out);
                case "tpch-load" -> TpchCommand.run(options, password, out);
                default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
            };
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            err.println();
            err.print(USAGE);
            return 2;
        } catch (NoSuchFileException e) {
            err.println(e.getFile() + " does not exist.");
            return 1;
        } catch (IOException e) {
            err.println(e.getMessage());
            return 1;
        }
    }
}
