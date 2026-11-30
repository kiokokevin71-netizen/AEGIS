package com.example.data.remote

import com.example.domain.model.AegisAlert
import com.example.domain.model.AlertCategory
import com.example.domain.model.AlertSeverity
import com.example.domain.model.MarketRegime
import com.example.domain.model.ScannedSignal
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.callbackFlow

class FirestoreSyncRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance()
) {
    private fun requireUserId(): String {
        return auth.currentUser?.uid ?: throw IllegalStateException("User not signed in")
    }

    private fun sanitizeDocId(raw: String): String {
        val clean = raw.replace("/", "_").replace("\\", "_").trim()
        return clean.ifBlank { "item_${System.currentTimeMillis()}" }.take(150)
    }

    fun observeSignals(uid: String): Flow<List<ScannedSignal>> {
        val path = "users/$uid/signals"
        val query = db.collection("users")
            .document(uid)
            .collection("signals")
            .orderBy("createdEpoch", Query.Direction.DESCENDING)
            .limit(100)

        return callbackFlow<List<ScannedSignal>> {
            val reg = query.addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    doc.toScannedSignalOrNull()
                } ?: emptyList()
                trySend(list)
            }
            awaitClose { reg.remove() }
        }.catch { err ->
            val firestoreEx = generateSequence(err) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (err is CancellationException && firestoreEx == null) throw err
            FirebaseFirestoreHelper.handleFirestoreError(firestoreEx ?: err, OperationType.LIST, path)
            emit(emptyList())
        }
    }

    fun observeAlerts(uid: String): Flow<List<AegisAlert>> {
        val path = "users/$uid/alerts"
        val query = db.collection("users")
            .document(uid)
            .collection("alerts")
            .orderBy("createdEpoch", Query.Direction.DESCENDING)
            .limit(200)

        return callbackFlow<List<AegisAlert>> {
            val reg = query.addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val list = snapshot?.documents?.mapNotNull { doc ->
                    doc.toAegisAlertOrNull()
                } ?: emptyList()
                trySend(list)
            }
            awaitClose { reg.remove() }
        }.catch { err ->
            val firestoreEx = generateSequence(err) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (err is CancellationException && firestoreEx == null) throw err
            FirebaseFirestoreHelper.handleFirestoreError(firestoreEx ?: err, OperationType.LIST, path)
            emit(emptyList())
        }
    }

    suspend fun upsertSignal(signal: ScannedSignal): Result<Unit> {
        val docId = sanitizeDocId(signal.id)
        var path = "users/<unauthenticated>/signals/$docId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/signals/$docId"
            val docRef = db.collection("users").document(uid).collection("signals").document(docId)
            val existing = docRef.get().awaitResult()
            if (existing.exists()) {
                val updates = buildMap<String, Any> {
                    put("status", signal.status.name)
                    signal.validationPassed?.let { put("validationPassed", it) }
                    if (signal.validationReasons.isNotEmpty()) {
                        put("validationReasons", signal.validationReasons.take(20))
                    }
                    signal.rejectionReason?.take(300)?.let { put("rejectionReason", it) }
                    signal.executionTicket?.let { put("executionTicket", it) }
                    signal.executionIntentId?.take(128)?.let { put("executionIntentId", it) }
                    signal.executionError?.take(300)?.let { put("executionError", it) }
                    put("instrumentLockGeneration", signal.instrumentLockGeneration.coerceAtLeast(1))
                    put("archived", signal.archived)
                    signal.invalidatedReason?.take(200)?.let { put("invalidatedReason", it) }
                    put("updatedEpoch", signal.updatedAtMs / 1000L)
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.update(updates).awaitResult()
            } else {
                val createdEpoch = signal.createdAtMs / 1000L
                val updatedEpoch = signal.updatedAtMs / 1000L
                val payload = buildMap<String, Any> {
                    put("symbol", signal.symbol.take(32).ifBlank { "XAUUSD" })
                    put("timeframe", signal.timeframe.take(16).ifBlank { "M1" })
                    put("direction", when (signal.direction) {
                        SignalDirection.BUY -> "BUY"
                        SignalDirection.SELL -> "SELL"
                        else -> "HOLD"
                    })
                    put("entryPrice", signal.entryPrice.coerceAtLeast(0.0001))
                    signal.stopLoss?.let { put("stopLoss", it) }
                    signal.takeProfit?.let { put("takeProfit", it) }
                    signal.riskRewardRatio?.let { put("riskRewardRatio", it) }
                    put("strategy", signal.strategy.take(100).ifBlank { "EMA_MOMENTUM_ATR_V1" })
                    put("confidence", signal.confidence.coerceIn(0.0, 1.0))
                    put("regime", signal.regime.name.take(64))
                    put("rationale", signal.rationale.take(500))
                    put("status", signal.status.name)
                    put("sourceBroker", signal.sourceBroker.take(100).ifBlank { "Deriv.com Limited" })
                    signal.ema9?.let { put("ema9", it) }
                    signal.ema21?.let { put("ema21", it) }
                    signal.ema50?.let { put("ema50", it) }
                    signal.rsi14?.let { put("rsi14", it) }
                    signal.atr14?.let { put("atr14", it) }
                    signal.spreadPoints?.let { put("spreadPoints", it) }
                    signal.quoteAgeSec?.let { put("quoteAgeSec", it.toLong()) }
                    signal.validationPassed?.let { put("validationPassed", it) }
                    if (signal.validationReasons.isNotEmpty()) {
                        put("validationReasons", signal.validationReasons.take(20))
                    }
                    signal.rejectionReason?.take(300)?.let { put("rejectionReason", it) }
                    signal.executionTicket?.let { put("executionTicket", it) }
                    signal.executionIntentId?.take(128)?.let { put("executionIntentId", it) }
                    signal.executionError?.take(300)?.let { put("executionError", it) }
                    put("instrumentLockGeneration", signal.instrumentLockGeneration.coerceAtLeast(1))
                    put("archived", signal.archived)
                    signal.invalidatedReason?.take(200)?.let { put("invalidatedReason", it) }
                    put("candleEpoch", signal.candleEpochSec)
                    put("createdEpoch", createdEpoch)
                    put("expiresEpoch", signal.expiresEpochSec ?: (createdEpoch + 180L))
                    put("updatedEpoch", updatedEpoch)
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.set(payload).awaitResult()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirebaseFirestoreHelper.handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun upsertAlert(alert: AegisAlert): Result<Unit> {
        val docId = sanitizeDocId(alert.id)
        var path = "users/<unauthenticated>/alerts/$docId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/alerts/$docId"
            val docRef = db.collection("users").document(uid).collection("alerts").document(docId)
            val existing = docRef.get().awaitResult()
            if (existing.exists()) {
                val alreadyAck = existing.getBoolean("acknowledged") == true
                if (alert.acknowledged && !alreadyAck) {
                    val updates = buildMap<String, Any> {
                        put("acknowledged", true)
                        alert.acknowledgedEpochSec?.let { put("acknowledgedEpoch", it) }
                        alert.acknowledgedBy?.take(64)?.let { put("acknowledgedBy", it) }
                        put("updatedAt", FieldValue.serverTimestamp())
                    }
                    docRef.update(updates).awaitResult()
                }
            } else {
                val payload = buildMap<String, Any> {
                    put("category", alert.category.name)
                    put("severity", alert.severity.name)
                    put("source", alert.source.take(64).ifBlank { "aegis" })
                    alert.symbol?.take(32)?.let { put("symbol", it) }
                    alert.signalId?.take(128)?.let { put("signalId", it) }
                    alert.ticket?.let { put("ticket", it) }
                    put("message", alert.message.take(600).ifBlank { "AEGIS Alert" })
                    put("dedupKey", alert.dedupKey.take(180).ifBlank { docId })
                    put("createdEpoch", alert.createdEpochSec)
                    put("acknowledged", alert.acknowledged)
                    alert.acknowledgedEpochSec?.let { put("acknowledgedEpoch", it) }
                    alert.acknowledgedBy?.take(64)?.let { put("acknowledgedBy", it) }
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }
                docRef.set(payload).awaitResult()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirebaseFirestoreHelper.handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun acknowledgeAlert(alertId: String, epochSec: Long, by: String): Result<Unit> {
        val docId = sanitizeDocId(alertId)
        var path = "users/<unauthenticated>/alerts/$docId"
        return try {
            val uid = requireUserId()
            path = "users/$uid/alerts/$docId"
            val docRef = db.collection("users").document(uid).collection("alerts").document(docId)
            val snap = docRef.get().awaitResult()
            if (snap.exists()) {
                docRef.update(
                    mapOf(
                        "acknowledged" to true,
                        "acknowledgedEpoch" to epochSec,
                        "acknowledgedBy" to by.take(64),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).awaitResult()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FirebaseFirestoreHelper.handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    private fun DocumentSnapshot.toScannedSignalOrNull(): ScannedSignal? {
        val symbol = getString("symbol") ?: return null
        val timeframe = getString("timeframe") ?: "M1"
        val dirStr = getString("direction") ?: "HOLD"
        val direction = when (dirStr) {
            "BUY" -> SignalDirection.BUY
            "SELL" -> SignalDirection.SELL
            else -> SignalDirection.HOLD
        }
        val status = SignalStatus.fromRaw(getString("status"))
        val createdEpoch = (get("createdEpoch") as? Number)?.toLong() ?: 0L
        val updatedEpoch = (get("updatedEpoch") as? Number)?.toLong() ?: createdEpoch
        val reasonsRaw = (get("validationReasons") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()

        return ScannedSignal(
            id = id,
            symbol = symbol,
            timeframe = timeframe,
            direction = direction,
            confidence = (get("confidence") as? Number)?.toDouble() ?: 0.0,
            entryPrice = (get("entryPrice") as? Number)?.toDouble() ?: 0.0,
            stopLoss = (get("stopLoss") as? Number)?.toDouble(),
            takeProfit = (get("takeProfit") as? Number)?.toDouble(),
            regime = runCatching { MarketRegime.valueOf(getString("regime") ?: "") }.getOrDefault(MarketRegime.NO_DATA),
            sourceBroker = getString("sourceBroker") ?: "Deriv.com Limited",
            winningAgent = getString("strategy") ?: "BRIDGE_SCANNER",
            rationale = getString("rationale") ?: "",
            candleEpochSec = (get("candleEpoch") as? Number)?.toLong() ?: 0L,
            createdAtMs = createdEpoch * 1000L,
            executionStatus = status.label,
            riskRewardRatio = (get("riskRewardRatio") as? Number)?.toDouble(),
            expiresEpochSec = (get("expiresEpoch") as? Number)?.toLong(),
            strategy = getString("strategy") ?: "EMA_MOMENTUM_ATR_V1",
            status = status,
            ema9 = (get("ema9") as? Number)?.toDouble(),
            ema21 = (get("ema21") as? Number)?.toDouble(),
            ema50 = (get("ema50") as? Number)?.toDouble(),
            rsi14 = (get("rsi14") as? Number)?.toDouble(),
            atr14 = (get("atr14") as? Number)?.toDouble(),
            spreadPoints = (get("spreadPoints") as? Number)?.toDouble(),
            quoteAgeSec = (get("quoteAgeSec") as? Number)?.toInt(),
            validationPassed = getBoolean("validationPassed"),
            validationReasons = reasonsRaw,
            rejectionReason = getString("rejectionReason"),
            updatedAtMs = updatedEpoch * 1000L,
            executionTicket = (get("executionTicket") as? Number)?.toLong(),
            executionIntentId = getString("executionIntentId"),
            executionError = getString("executionError"),
            instrumentLockGeneration = ((get("instrumentLockGeneration") as? Number)?.toInt() ?: 1).coerceAtLeast(1),
            archived = getBoolean("archived") == true,
            invalidatedReason = getString("invalidatedReason")
        )
    }

    private fun DocumentSnapshot.toAegisAlertOrNull(): AegisAlert? {
        val message = getString("message") ?: return null
        val createdEpoch = (get("createdEpoch") as? Number)?.toLong() ?: 0L
        val utc = java.time.Instant.ofEpochSecond(createdEpoch).toString()
        val ackEpoch = (get("acknowledgedEpoch") as? Number)?.toLong()
        return AegisAlert(
            id = id,
            dedupKey = getString("dedupKey") ?: id,
            category = AlertCategory.fromRaw(getString("category")),
            severity = AlertSeverity.fromRaw(getString("severity")),
            source = getString("source") ?: "bridge",
            symbol = getString("symbol"),
            signalId = getString("signalId"),
            ticket = (get("ticket") as? Number)?.toLong(),
            message = message,
            createdEpochSec = createdEpoch,
            createdUtc = utc,
            acknowledged = getBoolean("acknowledged") == true,
            acknowledgedEpochSec = ackEpoch,
            acknowledgedUtc = ackEpoch?.let { java.time.Instant.ofEpochSecond(it).toString() },
            acknowledgedBy = getString("acknowledgedBy")
        )
    }
}
