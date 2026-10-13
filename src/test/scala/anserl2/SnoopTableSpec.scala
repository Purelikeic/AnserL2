package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

object SnoopCases {
  // Columns are I, SC, UC, UD. Golden rows follow CPL2's Resp/Meta/DCT table.
  case class Row(op: UInt, data: Seq[Int], next: Seq[Int], resp: Seq[Int], fwd: Seq[Int],
    retData: Seq[Int] = Seq(0, 0, 0, 0), stable: Boolean = false, illegalRet: Boolean = false,
    forwarded: Boolean = false)
  private val noData = Seq(0, 0, 0, 0)
  private val dirtyData = Seq(0, 0, 0, 1)
  private val shared = Seq(0, 1, 1, 1)
  private val retained = Seq(0, 1, 2, 3)
  private val invalid = Seq(0, 0, 0, 0)
  val rows = Seq(
    Row(DownstreamSnoopOpcode.SnpShared, dirtyData, shared, Seq(0,1,1,5), noData, Seq(0,1,0,0)),
    Row(DownstreamSnoopOpcode.SnpClean, dirtyData, shared, Seq(0,1,1,5), noData, Seq(0,1,0,0)),
    Row(DownstreamSnoopOpcode.SnpNotSharedDirty, dirtyData, shared, Seq(0,1,1,5), noData, Seq(0,1,0,0)),
    Row(DownstreamSnoopOpcode.SnpOnce, Seq(0,0,1,1), retained, Seq(0,1,2,2), noData, Seq(0,1,0,0), stable = true),
    Row(DownstreamSnoopOpcode.SnpUnique, dirtyData, invalid, Seq(0,0,0,4), noData, Seq(0,1,0,0)),
    Row(DownstreamSnoopOpcode.SnpPreferUnique, dirtyData, invalid, Seq(0,0,0,4), noData, Seq(0,1,0,0)),
    Row(DownstreamSnoopOpcode.SnpUniqueStash, dirtyData, invalid, Seq(0,0,0,4), noData, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpCleanInvalid, dirtyData, invalid, Seq(0,0,0,4), noData, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpMakeInvalid, noData, invalid, invalid, noData, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpMakeInvalidStash, noData, invalid, invalid, noData, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpStashShared, noData, retained, Seq(0,1,2,2), noData, stable = true, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpStashUnique, noData, retained, Seq(0,1,2,2), noData, stable = true, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpQuery, noData, retained, Seq(0,1,2,2), noData, stable = true, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpCleanShared, dirtyData, Seq(0,1,2,2), Seq(0,1,2,6), noData, illegalRet = true),
    Row(DownstreamSnoopOpcode.SnpSharedFwd, dirtyData, shared, Seq(0,1,1,5), shared, Seq(0,1,1,1), forwarded = true),
    Row(DownstreamSnoopOpcode.SnpCleanFwd, dirtyData, shared, Seq(0,1,1,5), shared, Seq(0,1,1,1), forwarded = true),
    Row(DownstreamSnoopOpcode.SnpNotSharedDirtyFwd, dirtyData, shared, Seq(0,1,1,5), shared, Seq(0,1,1,1), forwarded = true),
    Row(DownstreamSnoopOpcode.SnpOnceFwd, noData, retained, Seq(0,1,2,2), noData, stable = true, illegalRet = true, forwarded = true),
    Row(DownstreamSnoopOpcode.SnpUniqueFwd, noData, invalid, invalid, Seq(0,2,2,6), illegalRet = true, forwarded = true),
    Row(DownstreamSnoopOpcode.SnpPreferUniqueFwd, noData, invalid, invalid, Seq(0,2,2,6), forwarded = true))
  // Golden reverse-probe targets: toN/toB/toT from CPL2, with explicit
  // Compact CHI discard opcodes for MakeInvalid. Values are CCHI SNP encodings.
  val reverseOpcode = Map(0x01 -> 2, 0x02 -> 2, 0x03 -> 3, 0x04 -> 2,
    0x05 -> 1, 0x06 -> 0, 0x07 -> 1, 0x08 -> 3, 0x09 -> 1, 0x0a -> 0,
    0x0b -> 3, 0x0c -> 3, 0x10 -> 3, 0x11 -> 2, 0x12 -> 2, 0x13 -> 3,
    0x14 -> 2, 0x15 -> 1, 0x16 -> 1, 0x17 -> 1)
  val states = Seq(CacheState.I, CacheState.SC, CacheState.UC, CacheState.UD)
}

class SnoopTableProbe extends Module {
  val io = IO(new Bundle {
    val opcode = Input(UInt(5.W))
    val state = Input(CacheState())
    val retToSrc = Input(Bool())
    val hit = Input(Bool())
    val resp = Output(UInt(3.W))
    val next = Output(CacheState())
    val dataReturned = Output(Bool())
    val fwdState = Output(UInt(3.W))
    val retToSrcIllegal = Output(Bool())
    val reverseOpcode = Output(UInt(2.W))
  })
  io.resp := DownstreamSnoopTable.response(io.opcode, io.hit, io.state, io.retToSrc)
  io.next := DownstreamSnoopTable.finalState(io.opcode, io.state)
  io.dataReturned := DownstreamSnoopTable.dataReturned(io.opcode, io.hit, io.state, io.retToSrc)
  io.fwdState := DownstreamSnoopTable.fwdState(io.opcode, io.hit, io.state)
  io.retToSrcIllegal := DownstreamSnoopTable.retToSrcIllegal(io.opcode) && io.retToSrc
  io.reverseOpcode := DownstreamSnoopTable.reverseSnoop(io.opcode, io.state)
}

class SnoopTableSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "match CPL2 golden Snoop rows for every opcode and coherence state" in {
    test(new SnoopTableProbe) { dut =>
      for (row <- SnoopCases.rows; state <- 0 until 4; ret <- Seq(false, true)) {
        dut.io.opcode.poke(row.op)
        dut.io.state.poke(SnoopCases.states(state))
        dut.io.hit.poke((state != 0).B)
        dut.io.retToSrc.poke(ret.B)
        dut.io.retToSrcIllegal.expect((row.illegalRet && ret).B)
        dut.io.reverseOpcode.expect(SnoopCases.reverseOpcode(row.op.litValue.toInt).U)
        if (!ret || !row.illegalRet) {
          dut.io.resp.expect(row.resp(state).U)
          dut.io.next.expect(SnoopCases.states(row.next(state)))
          dut.io.dataReturned.expect((row.data(state) != 0 || ret && row.retData(state) != 0).B)
          dut.io.fwdState.expect(row.fwd(state).U)
        }
      }
    }
  }
}

class SnoopIntegrationSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "use every Snoop row for MainPipe response, DCT, and final directory state" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MainPipe(p)) { dut =>
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.refillBufResp_s3.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      dut.io.nestedwbDataValid.poke(false.B)
      dut.io.writeBackAllocId.poke(2.U)
      dut.io.mshrAllocPtr.poke(0.U)
      dut.io.dsError_s5.poke(false.B)
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.io.cchiTXDATTask.ready.poke(true.B)
      dut.io.chiTXRSPTask.ready.poke(true.B)
      dut.io.chiTXDATTask.ready.poke(true.B)
      dut.io.chiDCTTask.ready.poke(true.B)
      for (row <- SnoopCases.rows; state <- 0 until 4; ret <- Seq(false, true) if !ret || !row.illegalRet) {
        dut.io.taskFromArb_s2.valid.poke(true.B)
        val task = dut.io.taskFromArb_s2.bits
        task.channel.poke(TaskChannel.Snp)
        task.opcode.poke(InternalOpcode.Snoop)
        task.chiOpcode.poke(row.op)
        task.mshrTask.poke(true.B)
        task.useMetaSnapshot.poke(true.B)
        task.dirHit.poke((state != 0).B)
        task.meta.state.poke(state.U)
        task.meta.client.poke(false.B)
        task.retToSrc.poke(ret.B)
        task.replaceData.poke((state != 0).B)
        task.srcID.poke(8.U)
        task.txnID.poke(9.U)
        task.fwdNID.poke(10.U)
        task.fwdTxnID.poke(11.U)
        task.writeBackId.poke(2.U)
        dut.io.writeBackBufResp_s3.valid.poke((state != 0).B)
        dut.io.writeBackBufResp_s3.bits.data(0).poke("h1111".U)
        dut.io.writeBackBufResp_s3.bits.data(1).poke("h2222".U)
        val data = row.data(state) != 0 || ret && row.retData(state) != 0
        val dct = row.forwarded && state != 0
        dut.io.mshrAlloc_s3.valid.expect(false.B)
        dut.io.chiTXRSPTask.valid.expect((!data).B)
        dut.io.chiTXDATTask.valid.expect(data.B)
        dut.io.chiDCTTask.valid.expect(dct.B)
        if (data) {
          dut.io.chiTXDATTask.bits.task.resp.expect(row.resp(state).U)
          dut.io.chiTXDATTask.bits.task.fwdState.expect(row.fwd(state).U)
          dut.io.chiTXDATTask.bits.data.data(1).expect("h2222".U)
        } else {
          dut.io.chiTXRSPTask.bits.resp.expect(row.resp(state).U)
          dut.io.chiTXRSPTask.bits.chiOpcode.expect(if (dct) DownstreamResponseOpcode.SnpRespFwded
            else DownstreamResponseOpcode.SnpResp)
        }
        if (dct) {
          dut.io.chiDCTTask.bits.task.tgtID.expect(10.U)
          dut.io.chiDCTTask.bits.task.txnID.expect(11.U)
          dut.io.chiDCTTask.bits.task.homeNID.expect(8.U)
          dut.io.chiDCTTask.bits.task.dbID.expect(9.U)
          dut.io.chiDCTTask.bits.task.resp.expect(row.fwd(state).U)
        }
        // A probe replay commits its resulting metadata even for an operation
        // whose coherence state is unchanged; the local fast path is separate.
        dut.io.metaWReq.valid.expect((state != 0).B)
        if (state != 0) dut.io.metaWReq.bits.meta.state.expect(SnoopCases.states(row.next(state)))
        dut.clock.step()
        dut.io.taskFromArb_s2.valid.poke(false.B)
        dut.io.writeBackBufResp_s3.valid.poke(false.B)
        dut.clock.step(2)
        dut.io.mshrDone.valid.expect(false.B)
        dut.io.chiTXDATTask.valid.expect(false.B)
        dut.io.chiDCTTask.valid.expect(false.B)
      }
    }
  }
}
