package dev.ledgerline.ledger;

import org.springframework.test.context.TestPropertySource;

/** The same promises with the queue for credits, which is off by default (ADR-0044). */
@LedgerIntegrationTest
@TestPropertySource(properties = "ledger.posting.credit-admission-enabled=true")
class IdempotentApiWithCreditQueueIntegrationTest extends IdempotentApiIntegrationTest {}
