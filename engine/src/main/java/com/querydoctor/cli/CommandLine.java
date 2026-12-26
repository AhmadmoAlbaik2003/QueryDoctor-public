package com.querydoctor.cli;

import com.querydoctor.db.ConnectionProfile;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.analysis.AnalysisRequest;
import com.querydoctor.model.benchmark.BenchmarkRequest;
import com.querydoctor.model.query.TypedParameter;
import java.io.Console;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The options of the command line, checked and turned into requests. A wrong one is an IllegalArgumentException. */
final class CommandLine {

    static final String USAGE = """
            Usage: java -jar querydoctor.jar --file query.sql --database NAME --user NAME [options]

              --host NAME          default localhost
              --port NUMBER        default 5432
              --schema NAME        schema of table names without one, default public
              --root-cert FILE     certificate authority of a remote server, if it is a private one
              --param TYPE=VALUE   sample value for $1, then $2, and so on; repeat in order
              --plan FILE          saved output of EXPLAIN (ANALYZE, FORMAT JSON) for this statement
              --budget NUMBER      how many indexes to test, default 3
              --timeout SECONDS    default 30
              --benchmark ID       build the suggestions as real indexes and time them (E3); the
                                   database must be a benchmark copy marked with this ID
              --runs NUMBER        timed runs per state in a benchmark, default 30

            The password is read from the environment variable QUERYDOCTOR_PASSWORD, or asked for.
            With --stdio as the only option, the program serves the VS Code extension instead.
            Exit code: 0 analyzed (Completed or Partial), 1 not analyzed, 2 wrong usage.
            """;

    private static final Set<String> OPTIONS = Set.of("--file", "--database", "--user", "--host", "--port",
            "--schema", "--root-cert", "--param", "--plan", "--budget", "--timeout", "--benchmark", "--runs");

    private final Map<String, List<String>> given;

    private CommandLine(Map<String, List<String>> given) {
        this.given = given;
    }

    static CommandLine parse(String[] args) {
        Map<String, List<String>> given = new HashMap<>();
        for (int i = 0; i < args.length; i += 2) {
            if (!OPTIONS.contains(args[i])) {
                throw new IllegalArgumentException("Unknown option: " + args[i]);
            }
            if (i + 1 == args.length) {
                throw new IllegalArgumentException("A value is missing after " + args[i]);
            }
            given.computeIfAbsent(args[i], name -> new ArrayList<>()).add(args[i + 1]);
        }
        return new CommandLine(given);
    }

    AnalysisRequest analysis() {
        List<TypedParameter> parameters = new ArrayList<>();
        for (String parameter : given.getOrDefault("--param", List.of())) {
            int split = parameter.indexOf('=');
            if (split < 1) {
                throw new IllegalArgumentException("Write --param as TYPE=VALUE, for example bigint=128");
            }
            parameters.add(new TypedParameter(parameter.substring(0, split), parameter.substring(split + 1)));
        }
        AnalysisOptions defaults = AnalysisOptions.DEFAULTS;
        AnalysisOptions options = new AnalysisOptions(defaults.beamWidth(), defaults.maxKeyColumns(),
                number("--budget", defaults.plannerCallBudget(), 100), defaults.noiseThreshold(),
                defaults.minRows(), defaults.sortLimitFactor(),
                Duration.ofSeconds(number("--timeout", (int) defaults.deadline().toSeconds(), 3600)));
        Optional<String> plan = given.containsKey("--plan")
                ? Optional.of(read(one("--plan", null))) : Optional.empty();
        return new AnalysisRequest("1", read(required("--file")), parameters, "command line", 0, plan, options);
    }

    /** Empty when no benchmark was asked for. */
    Optional<BenchmarkRequest> benchmark(AnalysisRequest analysis) {
        if (!given.containsKey("--benchmark")) {
            return Optional.empty();
        }
        return Optional.of(new BenchmarkRequest(analysis, one("--benchmark", null),
                number("--runs", BenchmarkRequest.DEFAULT_RUNS, 200),
                BenchmarkRequest.DEFAULT_WARMUPS, List.of(), BenchmarkRequest.DEFAULT_DEADLINE));
    }

    /** @param password {@code null} to ask for it */
    ConnectionProfile profile(String password) {
        return new ConnectionProfile("command line", one("--host", "localhost"),
                number("--port", 5432, 65_535), required("--database"),
                required("--user"), password == null ? askPassword() : password,
                one("--schema", "public"), Optional.ofNullable(one("--root-cert", null)));
    }

    private String required(String option) {
        if (!given.containsKey(option)) {
            throw new IllegalArgumentException("The option " + option + " is required.");
        }
        return one(option, null);
    }

    private String one(String option, String fallback) {
        List<String> values = given.getOrDefault(option, List.of());
        if (values.size() > 1) {
            throw new IllegalArgumentException("The option " + option + " may appear only once.");
        }
        return values.isEmpty() ? fallback : values.get(0);
    }

    private int number(String option, int fallback, int max) {
        String value = one(option, String.valueOf(fallback));
        try {
            int number = Integer.parseInt(value);
            if (number >= 1 && number <= max) {
                return number;
            }
        } catch (NumberFormatException e) {
            // Reported below.
        }
        throw new IllegalArgumentException("The option " + option + " needs a number from 1 to " + max + ".");
    }

    private static String read(String file) {
        try {
            byte[] bytes = Files.readAllBytes(Path.of(file));
            if (bytes.length >= 2 && (bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xFE
                    || bytes[0] == (byte) 0xFE && bytes[1] == (byte) 0xFF)) {
                return new String(bytes, StandardCharsets.UTF_16); // What > writes in Windows PowerShell.
            }
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return text.startsWith("﻿") ? text.substring(1) : text; // Windows editors may add a BOM.
        } catch (IOException | InvalidPathException e) {
            throw new IllegalArgumentException("Cannot read the file " + file + " as UTF-8 text.");
        }
    }

    private static String askPassword() {
        Console console = System.console();
        char[] password = console == null ? null : console.readPassword("Password: ");
        if (password == null) {
            throw new IllegalArgumentException("Set the environment variable " + Main.PASSWORD_VARIABLE + ".");
        }
        return new String(password);
    }
}
