# Refill history

The journal format and polling policy in the Apex9 adapter are based on the [Apex TruCare III v4 driver](https://github.com/russoturisto2026-create/aaps-apex-driver/tree/0d97643bd4be5d8c95380c53c3d899ee78279a1e/pump/apex/src/main/kotlin/app/aaps/pump/apex), in particular `protocol/ApexRefillRecord.kt` and `refill/RefillJournal.kt`. Both projects use the GNU Affero General Public License v3.

Apex9 uses its existing read queue and PumpSync. It validates complete batches, date representation, local clock ambiguity and link identity. No priming volume is entered as a bolus. Reading the journal is optional and disabled by default.
