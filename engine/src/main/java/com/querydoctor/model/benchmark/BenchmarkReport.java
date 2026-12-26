package com.querydoctor.model.benchmark;

import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisStatus;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * The answer to one benchmark request.
 *
 * @param analysis    the analysis on the benchmark database, empty when the database was refused
 * @param results     one per measured index, in the order of the recommendations
 * @param limitations what was not measured, or what could not be cleaned up
 */
public record BenchmarkReport(
        BenchmarkRequest request,
        AnalysisStatus status,
        Optional<AnalysisProblem> problem,
        Optional<AnalysisReport> analysis,
        List<BenchmarkResult> results,
        List<String> limitations,
        Duration elapsed) {

    public BenchmarkReport {
        results = List.copyOf(results);
        limitations = List.copyOf(limitations);
    }
}
