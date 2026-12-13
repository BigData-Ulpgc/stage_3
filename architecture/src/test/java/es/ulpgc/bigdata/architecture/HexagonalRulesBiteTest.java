package es.ulpgc.bigdata.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;
import es.ulpgc.bigdata.adapters.http.archfixture.AdapterUsingTheWorker;
import es.ulpgc.bigdata.adapters.indexlocal.archfixture.AdapterUsingAnotherAdapter;
import es.ulpgc.bigdata.adapters.searchlocal.archfixture.OtherAdapter;
import es.ulpgc.bigdata.core.application.archfixture.SomeUseCase;
import es.ulpgc.bigdata.core.domain.archfixture.DomainUsingApplication;
import es.ulpgc.bigdata.core.domain.archfixture.DomainUsingGson;
import es.ulpgc.bigdata.core.domain.archfixture.DomainUsingHazelcast;
import es.ulpgc.bigdata.core.domain.archfixture.DomainUsingJavalin;
import es.ulpgc.bigdata.core.domain.archfixture.DomainUsingMongo;
import es.ulpgc.bigdata.core.domain.archfixture.DomainUsingStage2;
import es.ulpgc.bigdata.core.domain.archfixture.PureDomain;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each rule fails on a class written to break it (src/test, so the real check never sees them).
 * Without this, a rule with a typo in a package name would pass forever.
 */
class HexagonalRulesBiteTest {

    private static JavaClasses load(Class<?>... classes) {
        return new ClassFileImporter().importClasses(classes);
    }

    private static void assertViolated(ArchRule rule, Class<?>... classes) {
        assertTrue(rule.evaluate(load(classes)).hasViolation(), rule.getDescription() + " was not violated");
    }

    @ParameterizedTest
    @ValueSource(classes = {DomainUsingJavalin.class, DomainUsingHazelcast.class, DomainUsingMongo.class,
            DomainUsingGson.class})
    void theCoreCannotImportAFramework(Class<?> violating) {
        assertViolated(HexagonalRules.CORE_DEPENDS_ONLY_ON_THE_JDK, violating);
    }

    @Test
    void aPureDomainClassPasses() {
        assertFalse(HexagonalRules.CORE_DEPENDS_ONLY_ON_THE_JDK.evaluate(load(PureDomain.class)).hasViolation());
    }

    @Test
    void theDomainCannotUseTheApplication() {
        assertViolated(HexagonalRules.DOMAIN_DOES_NOT_DEPEND_ON_APPLICATION,
                DomainUsingApplication.class, SomeUseCase.class);
    }

    @Test
    void anAdapterCannotUseAnother() {
        assertViolated(HexagonalRules.ADAPTERS_DO_NOT_DEPEND_ON_EACH_OTHER,
                AdapterUsingAnotherAdapter.class, OtherAdapter.class);
    }

    @Test
    void nobodyCanUseTheWorker() {
        assertViolated(HexagonalRules.NOTHING_DEPENDS_ON_THE_WORKER, AdapterUsingTheWorker.class);
    }

    @Test
    void stage3CannotUseStage2() {
        assertViolated(HexagonalRules.STAGE3_DOES_NOT_USE_STAGE2, DomainUsingStage2.class);
    }
}
