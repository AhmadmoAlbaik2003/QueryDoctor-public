package com.querydoctor;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.querydoctor.db.DatabaseSession;
import com.querydoctor.db.SessionManager;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.sql.Connection;
import org.junit.jupiter.api.Test;

/** The rules of Section 3.6.3 and Figure 3.8 that the compiler cannot check. */
class ArchitectureTest {

    private static final String[] ANALYSIS_CORE = {
        "com.querydoctor.parse..", "com.querydoctor.plan..", "com.querydoctor.candidate..",
        "com.querydoctor.rank..", "com.querydoctor.model.."};

    private static final JavaClasses ENGINE = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests()).importPackages("com.querydoctor");

    @Test
    void theAnalysisCoreDoesNoInputOrOutput() {
        noClasses().that().resideInAnyPackage(ANALYSIS_CORE)
                .should().dependOnClassesThat().resideInAnyPackage(
                        "java.io..", "java.nio..", "java.net..", "java.sql..", "javax.sql..", "org.postgresql..")
                .check(ENGINE);
    }

    @Test
    void theAnalysisCoreDoesNotKnowTheRestOfTheEngine() {
        noClasses().that().resideInAnyPackage(ANALYSIS_CORE)
                .should().dependOnClassesThat().resideInAnyPackage("com.querydoctor.db..",
                        "com.querydoctor.coordinator..", "com.querydoctor.rpc..", "com.querydoctor.cli..")
                .check(ENGINE);
    }

    @Test
    void onlyTheDatabaseAdaptersUseJdbc() {
        noClasses().that().resideOutsideOfPackage("com.querydoctor.db..")
                .should().dependOnClassesThat().resideInAnyPackage("java.sql..", "javax.sql..", "org.postgresql..")
                .check(ENGINE);
    }

    @Test
    void onlyTheSessionManagerOpensSessions() {
        noClasses().that().doNotHaveFullyQualifiedName(SessionManager.class.getName())
                .should().callConstructor(DatabaseSession.class, Connection.class, long.class)
                .orShould().dependOnClassesThat().resideInAnyPackage("javax.sql..", "org.postgresql.ds..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.sql.DriverManager")
                .check(ENGINE);
    }

    @Test
    void theExtensionAndTheCommandLineReachTheStagesOnlyThroughTheCoordinator() {
        noClasses().that().resideInAnyPackage("com.querydoctor.rpc..", "com.querydoctor.cli..")
                .should().dependOnClassesThat().resideInAnyPackage("com.querydoctor.parse..", "com.querydoctor.plan..",
                        "com.querydoctor.candidate..", "com.querydoctor.rank..")
                .orShould().dependOnClassesThat().areAssignableTo(DatabaseSession.class)
                .orShould().dependOnClassesThat().areAssignableTo(SessionManager.class)
                .check(ENGINE);
    }

    @Test
    void packagesDoNotDependOnEachOtherInCircles() {
        slices().matching("com.querydoctor.(*)..").should().beFreeOfCycles().check(ENGINE);
    }
}
