package dev.ledgerline.notification;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import com.tngtech.archunit.lang.ArchRule;
import dev.ledgerline.testsupport.architecture.LedgerlineArchitectureRules;

@AnalyzeClasses(packages = "dev.ledgerline.notification", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests LEDGERLINE_RULES = ArchTests.in(LedgerlineArchitectureRules.class);

    @ArchTest
    static final ArchRule CROSS_TENANT_CODE = LedgerlineArchitectureRules.onlyTheseWorkAcrossTenants(
            "JdbcDeliveryStore"); // takes webhooks that are due, and forgets old ones
}
