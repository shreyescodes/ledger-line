# Ledgerline walkthrough transcript

This silent recording follows a simulated payment from the live feed to the
ledger, then shows how an operator resolves a settlement discrepancy.
The video includes the captions below. A [WebVTT file](walkthrough.vtt)
contains the same text with precise timings.

The [dashboard guide for the recorded version](https://github.com/shreyescodes/ledger-line/blob/7b0b7887993584b16b85f292938fa25d0a8c1ce6/web/ops-dashboard/README.md)
explains how to create a demo tenant and enable the optional simulator controls.
The recording uses extra test payments and an isolated mock payment provider.
Credential entry is omitted.

- **0:00** Ledgerline operations console. Five requests. One transfer.

## Sign-in and tenant selection

- **0:03** Sign in with Keycloak using an operator account.
- **0:07** Enter the demo tenant’s ID to open its workspace.

## Live payments and failed transfers

- **0:11** The live feed groups payments by status. One has failed.
- **0:15** A new ₹75 top-up arrives. The feed now shows five payments.
- **0:19** Filter by Failed to isolate the ₹900 transfer.
- **0:22** The wallet had insufficient funds, so the ₹900 transfer never posted.
- **0:27** Back in Payments, paste a payment ID to look up a ₹500 top-up.
- **0:32** The timeline shows when the provider confirmed the top-up.

## Ledger entries and wallet balances

- **0:37** The ledger debits the clearing account and credits the wallet ₹500.
- **0:42** Open the wallet to compare the ledger, held and available balances.
- **0:46** The ₹500 top-up and a ₹25 transfer add up to ₹525.

## Provider faults and duplicate requests

- **0:51** Simulate one error after the provider processes a payment.
- **0:56** Choose LOST to suppress the webhook, then apply the settings.
- **1:00** Enter both wallet IDs and set the transfer amount to ₹125.
- **1:05** Send five requests at once with the same idempotency key.
- **1:09** One original and four replays produced a single ledger transaction.
- **1:14** Open the shared payment ID to follow the transfer from hold to posting.
- **1:19** The payer’s ₹125 debit matches the recipient’s ₹125 credit.
- **1:23** Reset the simulator to restore normal webhook delivery.

## Settlement reconciliation

- **1:27** Filter open reconciliation breaks by amount mismatch.
- **1:31** The provider settled ₹501. The books show ₹500 for the same top-up.
- **1:36** Select the wallet for the ₹1 difference and record the reason.
- **1:42** The audit history records the operator, the note and the adjustment ID.
- **1:47** The wallet now holds ₹401 after the ₹125 debit and ₹1 adjustment.

## Ledger checks and service health

- **1:53** The invariant monitor shows scheduled checks across all tenants.
- **1:57** Run a fresh check for this tenant. All seven checks pass.
- **2:02** Both circuit breakers are closed. The retry queue is empty.
- **2:06** Both notification consumers are caught up.

## Light mode and mobile layout

- **2:10** Switch to light mode while keeping the same payments in view.
- **2:14** Open the tenant selector to switch workspaces.
- **2:18** On a phone, each payment appears as a compact row.
- **2:21** Tap the ₹125 transfer to open its details.
- **2:25** Open the menu to reach the other tools.

## Viewer permissions and sign-out

- **2:28** A viewer can inspect payments. The operator tools are hidden.
- **2:32** Filter by Resolved to find the same settlement break.
- **2:36** The viewer can read the audit history and the resolution note.
- **2:40** Use the sign-out button at the bottom of the sidebar.
- **2:43** The console returns to the sign-in screen.
