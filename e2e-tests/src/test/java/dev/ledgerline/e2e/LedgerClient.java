package dev.ledgerline.e2e;

/** What the tests ask of the ledger directly. */
final class LedgerClient {

    private final ApiClient ledger;

    LedgerClient(ApiClient ledger) {
        this.ledger = ledger;
    }

    String openAccount(String type) throws InterruptedException {
        return ledger.post("/v1/accounts", """
                {"type":"%s","currency":"INR"}""".formatted(type)).get("id").asString();
    }

    void fund(String clearing, String wallet, long amount) throws InterruptedException {
        ledger.post("/v1/transactions", """
                {"type":"TOP_UP","entries":[
                 {"accountId":"%s","side":"DEBIT","amount":%d,"currency":"INR"},
                 {"accountId":"%s","side":"CREDIT","amount":%d,"currency":"INR"}]}""".formatted(clearing, amount, wallet, amount));
    }

    /** Returns the id of the transaction. */
    String transfer(String from, String to, long amount) throws InterruptedException {
        return ledger.post("/v1/transfers", """
                {"fromAccountId":"%s","toAccountId":"%s","amount":%d,"currency":"INR"}""".formatted(from, to, amount))
                .get("id")
                .asString();
    }
}
