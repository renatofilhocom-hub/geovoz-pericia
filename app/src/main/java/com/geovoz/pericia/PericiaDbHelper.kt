package com.geovoz.pericia

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Ponto(
    val id: Long = 0, val trabalho: String, val nome: String, val nota: String,
    val latitude: Double, val longitude: Double, val altitude: Double?,
    val precisao: Float?, val dataUtc: Long, val salvoUtc: Long,
    val audio: String?, val origem: String, val simulada: Boolean
)

class PericiaDbHelper(context: Context) : SQLiteOpenHelper(context, "pericia.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE pontos (
            id INTEGER PRIMARY KEY AUTOINCREMENT, trabalho TEXT NOT NULL,
            nome TEXT NOT NULL, nota TEXT NOT NULL, latitude REAL NOT NULL,
            longitude REAL NOT NULL, altitude REAL, precisao REAL,
            data_utc INTEGER NOT NULL, salvo_utc INTEGER NOT NULL,
            audio TEXT, origem TEXT NOT NULL, simulada INTEGER NOT NULL
        )""".trimIndent())
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Migração não definida: $oldVersion -> $newVersion")
    }
    fun inserir(p: Ponto): Long = writableDatabase.insertOrThrow("pontos", null, ContentValues().apply {
        put("trabalho", p.trabalho); put("nome", p.nome); put("nota", p.nota)
        put("latitude", p.latitude); put("longitude", p.longitude)
        put("altitude", p.altitude); put("precisao", p.precisao)
        put("data_utc", p.dataUtc); put("salvo_utc", p.salvoUtc)
        put("audio", p.audio); put("origem", p.origem); put("simulada", if (p.simulada) 1 else 0)
    })
    fun listar(): List<Ponto> {
        val pontos = mutableListOf<Ponto>()
        readableDatabase.query("pontos", null, null, null, null, null, "id ASC").use { c ->
            fun ix(n: String) = c.getColumnIndexOrThrow(n)
            fun texto(n: String) = c.getString(ix(n))
            fun numero(n: String) = if (c.isNull(ix(n))) null else c.getDouble(ix(n))
            while (c.moveToNext()) pontos.add(Ponto(
                c.getLong(ix("id")), texto("trabalho"), texto("nome"), texto("nota"),
                c.getDouble(ix("latitude")), c.getDouble(ix("longitude")), numero("altitude"),
                numero("precisao")?.toFloat(), c.getLong(ix("data_utc")), c.getLong(ix("salvo_utc")),
                if (c.isNull(ix("audio"))) null else texto("audio"), texto("origem"), c.getInt(ix("simulada")) != 0
            ))
        }
        return pontos
    }
}
