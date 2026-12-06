package com.docpilot.worker;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import org.springframework.kafka.core.KafkaTemplate;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Module and layer rules (Phase 4, ADR-0001). Gradle already prevents a library from compiling against a module it
 * does not depend on; these rules cover what Gradle cannot see. The worker's test classpath holds every library,
 * so the library rules live here; API-specific rules are in the API's ArchitectureTest.
 */
@AnalyzeClasses(packages = "com.docpilot", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainIsFrameworkFree = noClasses().that().resideInAPackage("com.docpilot.domain..")
            .and().resideOutsideOfPackage("..testsupport..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "org.apache.kafka..",
                    "com.docpilot.persistence..", "com.docpilot.messaging..", "com.docpilot.ai..",
                    "com.docpilot.storage..", "com.docpilot.observability..", "com.docpilot.api..", "com.docpilot.worker..")
            .because("the domain model holds the business rules and must not depend on infrastructure");

    @ArchTest
    static final ArchRule entitiesHaveNoPublicSetters = methods().that().areDeclaredInClassesThat()
            .areAnnotatedWith(Entity.class).and().areDeclaredInClassesThat().resideInAPackage("com.docpilot.domain..")
            .and().arePublic().and().haveNameStartingWith("set")
            .should().bePrivate().allowEmptyShould(true)
            .because("state changes go through domain methods that enforce the state machines (F-15)");

    @ArchTest
    static final ArchRule librariesDoNotDependOnApps = noClasses().that().resideInAPackage("com.docpilot.(*)..")
            .and().resideOutsideOfPackages("com.docpilot.api..", "com.docpilot.worker..", "..testsupport..")
            .should().dependOnClassesThat().resideInAnyPackage("com.docpilot.api..", "com.docpilot.worker..");

    @ArchTest
    static final ArchRule persistenceDoesNotKnowMessaging = noClasses().that().resideInAPackage("com.docpilot.persistence..")
            .should().dependOnClassesThat().resideInAnyPackage("com.docpilot.messaging..", "com.docpilot.ai..",
                    "com.docpilot.storage..");

    @ArchTest
    static final ArchRule leafLibrariesStayLeaves = noClasses()
            .that().resideInAnyPackage("com.docpilot.observability..", "com.docpilot.ai..", "com.docpilot.storage..")
            .should().dependOnClassesThat().resideInAnyPackage("com.docpilot.domain..", "com.docpilot.persistence..",
                    "com.docpilot.messaging..");

    @ArchTest
    static final ArchRule eventsOnlyThroughTheOutbox = noClasses().that().resideOutsideOfPackage("com.docpilot.messaging..")
            .should().dependOnClassesThat().areAssignableTo(KafkaTemplate.class)
            .because("events are written with OutboxWriter inside the business transaction (F-02, CLAUDE.md)");

    @ArchTest
    static final ArchRule workerNeverUsesTheApi = noClasses().that().resideInAPackage("com.docpilot.worker..")
            .should().dependOnClassesThat().resideInAPackage("com.docpilot.api..");

    @ArchTest
    static final ArchRule consumersDelegateToServices = noClasses().that().resideInAPackage("com.docpilot.worker.consumer..")
            .should().dependOnClassesThat().haveSimpleNameEndingWith("Repository")
            .because("consumers translate records; services own transactions and persistence");
}
