package com.docpilot.api;

import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentRepository;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import java.util.UUID;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** API layer rules (Phases 4 and 5). Library rules: see the worker's ArchitectureTest. */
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

    @ArchTest
    static final ArchRule callerComesAsParameter = noClasses()
            .that().resideInAnyPackage("com.docpilot.api.controller..", "com.docpilot.api.service..")
            .should().dependOnClassesThat().haveFullyQualifiedName("org.springframework.security.core.context.SecurityContextHolder")
            .because("controllers receive the caller as AuthenticatedUser and pass the owner id to services (F-11)");

    @ArchTest
    static final ArchRule servicesDoNotUseUnscopedLookups = noClasses().that().resideInAPackage("com.docpilot.api.service..")
            .should().callMethod(DocumentRepository.class, "findById", Object.class)
            .orShould().callMethod(CommunicationRepository.class, "findById", Object.class)
            .orShould().callMethod(CommunicationRepository.class, "findByIdWithDocument", UUID.class)
            .because("every document/communication lookup in the API is scoped to the owner (IDOR, F-11)");
}
