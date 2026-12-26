package app.flickwallet.data.store

import android.database.sqlite.SQLiteDatabase
import app.flickwallet.core.ChainKind

internal object NoticeBaselines {
    fun open(db: SQLiteDatabase, walletId: Long, nowMs: Long) {
        db.execSQL("INSERT OR IGNORE INTO notify_baseline (wallet_id, since_ms) VALUES (?, ?)", arrayOf<Any>(walletId, nowMs))
        for (c in ChainKind.entries) {
            db.execSQL("INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms) VALUES (?, ?, ?)", arrayOf<Any>(walletId, c.name, nowMs))
        }
    }

    fun noteHead(db: SQLiteDatabase, walletId: Long, chain: ChainKind, head: Long?, nowMs: Long) {
        val exists = db.rawQuery("SELECT 1 FROM wallets WHERE id = ?", arrayOf(walletId.toString())).use { it.moveToFirst() }
        if (!exists) return
        val hasBaseline = db.rawQuery("SELECT 1 FROM notify_baseline WHERE wallet_id = ?", arrayOf(walletId.toString())).use { it.moveToFirst() }
        if (!hasBaseline) open(db, walletId, nowMs)
        db.execSQL("INSERT OR IGNORE INTO notify_chain (wallet_id, chain, since_ms) VALUES (?, ?, ?)", arrayOf<Any>(walletId, chain.name, nowMs))
        if (head == null) return
        db.execSQL("UPDATE notify_chain SET block = ? WHERE wallet_id = ? AND chain = ? AND block IS NULL", arrayOf<Any>(head, walletId, chain.name))
        if (chain == ChainKind.ETH) {
            db.execSQL(
                "UPDATE notify_baseline SET eth_block = (SELECT block FROM notify_chain WHERE wallet_id = ? AND chain = 'ETH') WHERE wallet_id = ? AND eth_block IS NULL",
                arrayOf<Any>(walletId, walletId),
            )
        }
    }
}
