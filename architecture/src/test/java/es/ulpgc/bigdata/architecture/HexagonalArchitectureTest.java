package es.ulpgc.bigdata.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks the rules of {@link HexagonalRules} over every production class of the project. */
@AnalyzeClasses(packages = HexagonalRules.ROOT, importOptions = ImportOption.DoNotIncludeTests.class)
class HexagonalArchitectureTest {

    @ArchTest
    static final ArchRule coreDependsOnlyOnTheJdk = HexagonalRules.CORE_DEPENDS_ONLY_ON_THE_JDK;

    @ArchTest
    static final ArchRule domainDoesNotDependOnApplication = HexagonalRules.DOMAIN_DOES_NOT_DEPEND_ON_APPLICATION;

    @ArchTest
    static final ArchRule adaptersDoNotDependOnEachOther = HexagonalRules.ADAPTERS_DO_NOT_DEPEND_ON_EACH_OTHER;

    @ArchTest
    static final ArchRule nothingDependsOnTheWorker = HexagonalRules.NOTHING_DEPENDS_ON_THE_WORKER;

    @ArchTest
    static final ArchRule stage3DoesNotUseStage2 = HexagonalRules.STAGE3_DOES_NOT_USE_STAGE2;

    /**
     * Empty rules are allowed while the modules fill up (archunit.properties), so a wrong import
     * would pass silently: this checks that the classes of the core and the worker are seen.
     */
    @Test
    void theImportSeesTheModules() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(HexagonalRules.ROOT);

        assertTrue(classes.containPackage(HexagonalRules.ROOT + ".core.domain"), "core/domain not imported");
        assertTrue(classes.containPackage(HexagonalRules.ROOT + ".worker"), "apps/worker not imported");
    }
}
