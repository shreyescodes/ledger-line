package dev.ledgerline.payment;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.ArchTests;
import com.tngtech.archunit.lang.ArchRule;
import dev.ledgerline.testsupport.architecture.LedgerlineArchitectureRules;

@AnalyzeClasses(packages = "dev.ledgerline.payment", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchTests LEDGERLINE_RULES = ArchTests.in(LedgerlineArchitectureRules.class);

    @ArchTest
    static final ArchRule CROSS_TENANT_CODE = LedgerlineArchitectureRules.onlyTheseWorkAcrossTenants(
            "JdbcPaymentStore", // takes payments that are due, and tells a webhook whose payment it is about
            "JdbcChargebackStore", // takes chargebacks that are due
            "JdbcCollectStore", // finds collect requests whose time is up
            "JdbcUnknownPayments", // records webhooks that belong to no tenant
            "JdbcRequestStore", // forgets old idempotency keys
            "JdbcPaymentFigures", // counts what is open, without saying whose it is
            "JdbcWebhookEvents"); // forgets old events
}
