package com.docpilot.api;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** API layer rules (Phase 4). Library rules: see the worker's ArchitectureTest. */
@AnalyzeClasses(packages = "com.docpilot.api", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule controllersUseServices = noClasses().that().resideInAPackage("com.docpilot.api.controller..")
            .should().dependOnClassesThat().haveSimpleNameEndingWith("Repository")
            .because("controllers call services; services own transactions (F-18)");

    @ArchTest
    static final ArchRule controllersDoNotWriteEvents = noClasses().that().resideInAPackage("com.docpilot.api.controller..")
            .should().dependOnClassesThat().resideInAPackage("com.docpilot.messaging.outbox..");

    @ArchTest
    static final ArchRule apiHasNoAi = noClasses().that().resideInAPackage("com.docpilot.api..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.ai..", "com.docpilot.ai..")
            .because("generation runs in the worker (F-05); the API ships no LLM client (F-13)");
}
