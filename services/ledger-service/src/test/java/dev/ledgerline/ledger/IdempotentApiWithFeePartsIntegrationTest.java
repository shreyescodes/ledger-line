package dev.ledgerline.ledger;

/** Retries and races at the API, with an account for fees that has parts. */
@LedgerIntegrationTest
@WithFeeParts
class IdempotentApiWithFeePartsIntegrationTest extends IdempotentApiIntegrationTest {}
