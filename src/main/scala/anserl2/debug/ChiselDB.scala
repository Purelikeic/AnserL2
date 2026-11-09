package anserl2.debug

import chisel3._
import chisel3.experimental.StringParam
import chisel3.util._

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}
import scala.collection.mutable

/** Minimal self-contained ChiselDB writer for AnserL2 observability.
  * It emits DPI-C/SQLite source only when explicitly enabled by Elaborate.
  * The database path is outside functional RTL: Table.log adds a writer
  * blackbox, but no logged signal participates in control or handshake logic.
  */
object ChiselDB {
  private var enabled = false
  private val tables = mutable.LinkedHashMap.empty[String, Table[_ <: Record]]

  def init(enable: Boolean): Unit = {
    enabled = enable
    tables.clear()
  }

  def isEnabled: Boolean = enabled

  def createTable[T <: Record](name: String, hw: T): Table[T] = {
    tables.get(name) match {
      case Some(old) =>
        require(old.hw.getClass == hw.getClass,
          s"ChiselDB table $name was created with incompatible record types")
        old.asInstanceOf[Table[T]]
      case None =>
        val table = new Table[T](name, hw, enabled)
        tables += name -> table
        table
    }
  }

  def writeFiles(targetDir: String): Unit = {
    if (!enabled || tables.isEmpty) return
    val dir = Paths.get(targetDir)
    Files.createDirectories(dir)
    Files.write(dir.resolve("chisel_db.h"), header.getBytes(StandardCharsets.UTF_8))
    Files.write(dir.resolve("chisel_db.cpp"), cpp.getBytes(StandardCharsets.UTF_8))
  }

  private def header: String =
    """#ifndef ANSERL2_CHISEL_DB_H
      |#define ANSERL2_CHISEL_DB_H
      |#include <cstdint>
      |#include <sqlite3.h>
      |void anserl2_chisel_db_init(bool enable);
      |void anserl2_chisel_db_save(const char* filename);
      |#endif
      |""".stripMargin

  private def cpp: String = {
    val tableDefs = tables.values.map(_.cppDefinition).mkString("\n")
    val initCalls = tables.keys.map(n => s"  init_${sanitize(n)}();").mkString("\n")
    s"""#include \"chisel_db.h\"
       |#include <cstdio>
       |#include <cstdlib>
       |#include <cstring>
       |#include <sqlite3.h>
       |
       |static sqlite3* anserl2_db = nullptr;
       |static bool anserl2_dump = false;
       |static char* anserl2_error = nullptr;
       |
       |$tableDefs
       |
       |void anserl2_chisel_db_init(bool enable) {
       |  anserl2_dump = enable;
       |  if (!enable) return;
       |  if (anserl2_db != nullptr) return;
       |  if (sqlite3_open(\":memory:\", &anserl2_db) != SQLITE_OK) std::abort();
       |$initCalls
       |}
       |
       |void anserl2_chisel_db_save(const char* filename) {
       |  if (!anserl2_dump || anserl2_db == nullptr) return;
       |  sqlite3* disk = nullptr;
       |  if (sqlite3_open(filename, &disk) != SQLITE_OK) std::abort();
       |  sqlite3_backup* backup = sqlite3_backup_init(disk, \"main\", anserl2_db, \"main\");
       |  if (backup != nullptr) {
       |    sqlite3_backup_step(backup, -1);
       |    sqlite3_backup_finish(backup);
       |  }
       |  sqlite3_close(disk);
       |}
       |""".stripMargin
  }

  private[debug] def sanitize(name: String): String = name.replaceAll("[^A-Za-z0-9_]", "_")
}

class Table[T <: Record](val tableName: String, val hw: T, active: Boolean) {
  private val columns = hw.elements.toSeq.map { case (name, data) =>
    require(data.getWidth > 0, s"ChiselDB field $name has unknown/zero width")
    (name, data.getWidth)
  }
  private val symbol = ChiselDB.sanitize(tableName)

  def log(data: T, enable: Bool, site: String, clock: Clock, reset: Reset): Unit = {
    if (active) {
      val writer = Module(new TableWriter[T](symbol, tableName, hw, columns, site))
      writer.io.clock := clock
      writer.io.reset := reset
      writer.io.enable := enable
      val stamp = RegInit(0.U(64.W))
      stamp := stamp + 1.U
      writer.io.stamp := stamp
      writer.io.data := data
    }
  }

  private[debug] def cppDefinition: String = {
    val fields = columns.map { case (name, _) => s"uint64_t $name" }.mkString(", ")
    val names = columns.map(_._1).mkString(",")
    val args = columns.map(_._1).mkString(", ")
    val sqlFields = columns.map { case (name, _) => s"$name INTEGER NOT NULL" }.mkString(", ")
    s"""static void init_$symbol() {
       |  char sql[4096];
       |  std::snprintf(sql, sizeof(sql), \"CREATE TABLE $tableName (id INTEGER PRIMARY KEY AUTOINCREMENT, $sqlFields, stamp INTEGER, site TEXT);\");
       |  if (anserl2_db != nullptr) sqlite3_exec(anserl2_db, sql, nullptr, nullptr, &anserl2_error);
       |}
       |extern \"C\" void ${symbol}_write($fields, uint64_t stamp, const char* site) {
       |  if (!anserl2_dump || anserl2_db == nullptr) return;
       |  char sql[4096];
       |  std::snprintf(sql, sizeof(sql), \"INSERT INTO $tableName($names, stamp, site) VALUES(${"%llu, " * columns.size}%llu, '%s');\", $args, stamp, site);
       |  sqlite3_exec(anserl2_db, sql, nullptr, nullptr, &anserl2_error);
       |}
       |""".stripMargin
  }
}

private class TableWriter[T <: Record](
  symbol: String,
  tableName: String,
  hw: T,
  columns: Seq[(String, Int)],
  site: String
) extends BlackBox(Map("site" -> StringParam(site))) with HasBlackBoxInline {
  val io = IO(new Bundle {
    val clock = Input(Clock())
    val reset = Input(Reset())
    val enable = Input(Bool())
    val stamp = Input(UInt(64.W))
    val data = Input(hw.cloneType)
  })

  private val ports = columns.map { case (name, width) =>
    val v = s"data_$name"
    s"input [${width - 1}:0] $v"
  }.mkString(",\n  ")
  private val args = columns.map { case (name, _) => s"data_$name" }.mkString(", ")
  private val dpiArgs = columns.map { case (name, _) => s"input longint $name" }.mkString(",\n  ")

  setInline(s"${symbol}Writer.v",
    s"""import \"DPI-C\" function void %s_write(
       |  %s,
       |  input longint stamp,
       |  input string site
       |);
       |import \"DPI-C\" function void anserl2_chisel_db_init(input bit enable);
       |import \"DPI-C\" function void anserl2_chisel_db_save(input string filename);
       |module %sWriter(
       |  input clock,
       |  input reset,
       |  input enable,
       |  %s,
       |  input [63:0] stamp
       |);
       |  parameter string site = \"%s\";
       |  string db_path;
       |  initial begin
       |    if ($$value$$plusargs(\"CHISELDB_OUT=%%s\", db_path)) anserl2_chisel_db_init(1'b1);
       |    else if ($$test$$plusargs(\"CHISELDB\")) anserl2_chisel_db_init(1'b1);
       |  end
       |  final begin
       |    if ($$value$$plusargs(\"CHISELDB_OUT=%%s\", db_path)) anserl2_chisel_db_save(db_path);
       |  end
       |  always @(posedge clock) begin
       |    if (enable && !reset) %s_write(%s, stamp, site);
       |  end
       |endmodule
       |""".stripMargin.format(symbol, dpiArgs, symbol, ports, site, symbol, args))

  override def desiredName: String = s"${symbol}Writer"
}
