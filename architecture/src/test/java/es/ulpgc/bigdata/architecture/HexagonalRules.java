package es.ulpgc.bigdata.architecture;

import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * The rules of the hexagonal architecture (plan §4.1): the dependencies only point inwards.
 *
 * <pre>
 *   apps/worker  →  adapters/*  →  core/application  →  core/domain  →  JDK
 *        └──────────────────────────────┘ (the worker also uses the core)
 * </pre>
 *
 * Each rule is checked over the production classes by {@link HexagonalArchitectureTest}, and
 * {@link HexagonalRulesBiteTest} proves that each one fails on a class that breaks it.
 */
final class HexagonalRules {

    static final String ROOT = "es.ulpgc.bigdata";
    static final String CORE = ROOT + ".core..";
    static final String DOMAIN = ROOT + ".core.domain..";
    static final String APPLICATION = ROOT + ".core.application..";
    static final String ADAPTERS = ROOT + ".adapters..";
    static final String WORKER = ROOT + ".worker..";

    /** The Stage 2 packages, kept under the stage2 profile until their code is migrated. */
    static final String[] STAGE2 = {
            ROOT + ".config..", ROOT + ".coordination..", ROOT + ".datalake..", ROOT + ".datamart..",
            ROOT + ".http..", ROOT + ".model..", ROOT + ".ingestion..", ROOT + ".indexing..",
            ROOT + ".search..", ROOT + ".control..", ROOT + ".testsupport.."};

    private HexagonalRules() {
    }

    /** The core knows no technology: no Javalin, Hazelcast, MongoDB, Consul client, Gson, SLF4J... */
    static final ArchRule CORE_DEPENDS_ONLY_ON_THE_JDK = classes()
            .that().resideInAPackage(CORE)
            .should().onlyDependOnClassesThat().resideInAnyPackage(CORE, "java..")
            .as("the core (core/domain, core/application) depends only on itself and the JDK")
            .because("the two designs are two sets of adapters over the same core (plan §4.1)");

    /** The domain does not know the use cases nor the ports. */
    static final ArchRule DOMAIN_DOES_NOT_DEPEND_ON_APPLICATION = noClasses()
            .that().resideInAPackage(DOMAIN)
            .should().dependOnClassesThat().resideInAPackage(APPLICATION)
            .as("core/domain does not depend on core/application");

    /** An adapter never calls another one: they meet only through the ports, in apps/worker. */
    static final ArchRule ADAPTERS_DO_NOT_DEPEND_ON_EACH_OTHER = slices()
            .matching(ROOT + ".adapters.(*)..")
            .should().notDependOnEachOther()
            .as("adapters do not depend on each other");

    /** The composition root is the outermost layer: nobody depends on it. */
    static final ArchRule NOTHING_DEPENDS_ON_THE_WORKER = noClasses()
            .that().resideOutsideOfPackage(WORKER)
            .should().dependOnClassesThat().resideInAPackage(WORKER)
            .as("only apps/worker depends on apps/worker");

    /** Stage 2 code is moved into the new modules, never used from them. */
    static final ArchRule STAGE3_DOES_NOT_USE_STAGE2 = noClasses()
            .that().resideInAnyPackage(CORE, ADAPTERS, WORKER)
            .should().dependOnClassesThat().resideInAnyPackage(STAGE2)
            .as("Stage 3 modules do not use the Stage 2 modules")
            .because("their code is migrated, not linked (plan §3)");
}
