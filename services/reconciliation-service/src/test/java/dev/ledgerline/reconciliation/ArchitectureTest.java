package dev.ledgerline.reconciliation;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import com.tngtech.archunit.lang.ArchRule;
import dev.ledgerline.testsupport.architecture.LedgerlineArchitectureRules;

@AnalyzeClasses(packages = "dev.ledgerline.reconciliation", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests LEDGERLINE_RULES = ArchTests.in(LedgerlineArchitectureRules.class);

    @ArchTest
    static final ArchRule CROSS_TENANT_CODE = LedgerlineArchitectureRules.onlyTheseWorkAcrossTenants(
            "JdbcPostingStore", // finds resolutions that were interrupted
            "JdbcReconciliationFigures"); // counts what is open, without saying whose it is
}
