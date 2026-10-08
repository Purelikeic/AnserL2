package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MMIOBridgeSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "cover every MMIO read size and separated completion errors" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downReq.ready.poke(true.B)
      for (size <- 0 to 6) {
        dut.io.req.valid.poke(true.B)
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadNoSnp)
        dut.io.req.bits.size.poke(size.U)
        dut.io.req.bits.addr.poke((if (size < 6) 0x1020 else 0x1000).U)
        dut.io.req.bits.srcID.poke(3.U)
        dut.io.req.bits.tgtID.poke(1.U)
        dut.io.req.bits.txnID.poke((size + 1).U)
        dut.io.req.ready.expect(true.B)
        dut.clock.step()
        dut.io.req.valid.poke(false.B)
        dut.io.downReq.bits.size.expect(size.U)
        dut.io.downReq.bits.allowRetry.expect(false.B)
        dut.clock.step()
        val beats = if (size == 6) Seq(1, 0) else Seq(1)
        for (beat <- beats) {
          dut.io.downDat.valid.poke(true.B)
          dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.DataSepResp)
          dut.io.downDat.bits.dataID.poke((beat * 2).U)
          dut.io.downDat.bits.data.poke((100 + size * 2 + beat).U)
          dut.io.downDat.bits.respErr.poke(0.U)
          dut.clock.step()
          dut.io.downDat.valid.poke(false.B)
          if (beat == beats.head) {
            dut.io.upDat.valid.expect(false.B)
            dut.io.downRsp.valid.poke(true.B)
            dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.RespSepData)
            dut.io.downRsp.bits.respErr.poke(ChiRespErr.NDERR)
            dut.clock.step()
            dut.io.downRsp.valid.poke(false.B)
          }
          for (_ <- 0 until 4) {
            dut.io.upDat.valid.expect(true.B)
            dut.io.upDat.bits.dataID.expect(beat.U)
            dut.io.upDat.bits.data.expect((100 + size * 2 + beat).U)
            dut.io.upDat.bits.respErr.expect(ChiRespErr.NDERR)
            dut.clock.step()
          }
          dut.io.upDat.ready.poke(true.B)
          dut.clock.step()
          dut.io.upDat.ready.poke(false.B)
        }
      }
    }
  }

  it should "write the addressed upper beat and retain combined completion errors" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.req.valid.poke(false.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(false.B)
      for (error <- Seq(3, 0)) {
        dut.io.req.valid.poke(true.B)
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.WriteNoSnpPtl)
        dut.io.req.bits.addr.poke(0x2020.U)
        dut.io.req.bits.size.poke(2.U)
        dut.io.req.bits.txnID.poke(7.U)
        dut.clock.step()
        dut.io.req.valid.poke(false.B)
        dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.DBIDResp)
        dut.clock.step()
        dut.io.upDatIn.valid.poke(true.B)
        dut.io.upDatIn.bits.dataID.poke(1.U)
        dut.io.upDatIn.bits.data.poke(123.U)
        dut.io.upDatIn.bits.byteEnable.poke(15.U)
        dut.clock.step()
        dut.io.upDatIn.valid.poke(false.B)
        dut.clock.step()
        dut.io.downRsp.valid.poke(true.B)
        dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
        dut.io.downRsp.bits.srcID.poke(8.U)
        dut.io.downRsp.bits.dbID.poke(12.U)
        dut.io.downRsp.bits.respErr.poke(error.U)
        dut.clock.step()
        dut.io.downRsp.valid.poke(false.B)
        for (_ <- 0 until 5) {
          dut.io.downTxDat.valid.expect(true.B)
          dut.io.downTxDat.bits.dataID.expect(2.U)
          dut.io.downTxDat.bits.data.expect(123.U)
          dut.io.downTxDat.bits.byteEnable.expect(15.U)
          dut.clock.step()
        }
        dut.io.downTxDat.ready.poke(true.B)
        dut.clock.step()
        dut.io.downTxDat.ready.poke(false.B)
        dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
        dut.io.upRsp.bits.respErr.expect(error.U)
        dut.clock.step()
      }
    }
  }

  it should "join write completion with DBID and data in every legal arrival order" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.req.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(false.B)
      for (order <- 0 until 3) {
        dut.io.req.valid.poke(true.B)
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.WriteNoSnpPtl)
        dut.io.req.bits.size.poke(5.U)
        dut.io.req.bits.addr.poke(0x1000.U)
        dut.io.req.bits.txnID.poke((10 + order).U)
        dut.clock.step()
        dut.io.req.valid.poke(false.B)
        dut.clock.step() // upstream DBID accepted
        dut.io.upDatIn.valid.poke(true.B)
        dut.io.upDatIn.bits.dataID.poke(0.U)
        dut.io.upDatIn.bits.data.poke(123.U)
        dut.io.upDatIn.bits.byteEnable.poke(15.U)
        dut.clock.step()
        dut.io.upDatIn.valid.poke(false.B)
        dut.clock.step() // downstream request accepted
        def completion(): Unit = {
          dut.io.downRsp.valid.poke(true.B)
          dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.Comp)
          dut.io.downRsp.bits.respErr.poke(ChiRespErr.NDERR)
          dut.io.downRsp.ready.expect(true.B)
          dut.clock.step()
          dut.io.downRsp.valid.poke(false.B)
        }
        if (order == 0) completion() // Comp precedes DBID
        dut.io.downRsp.valid.poke(true.B)
        dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.DBIDResp)
        dut.io.downRsp.bits.respErr.poke(0.U)
        dut.io.downRsp.bits.srcID.poke(9.U)
        dut.io.downRsp.bits.dbID.poke(21.U)
        dut.clock.step()
        dut.io.downRsp.valid.poke(false.B)
        if (order == 1) completion() // Comp while write DAT is stalled
        for (_ <- 0 until 4) {
          dut.io.upRsp.valid.expect(false.B)
          dut.io.downTxDat.valid.expect(true.B)
          dut.io.downTxDat.bits.data.expect(123.U)
          dut.clock.step()
        }
        dut.io.downTxDat.ready.poke(true.B)
        if (order == 2) {
          dut.io.downRsp.valid.poke(true.B)
          dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.Comp)
          dut.io.downRsp.bits.respErr.poke(ChiRespErr.NDERR)
        }
        dut.clock.step() // final data and possibly Comp accepted together
        dut.io.downTxDat.ready.poke(false.B)
        dut.io.downRsp.valid.poke(false.B)
        dut.io.upRsp.valid.expect(true.B)
        dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
        dut.io.upRsp.bits.respErr.expect(ChiRespErr.NDERR)
        dut.io.upRsp.bits.txnID.expect((10 + order).U)
        dut.clock.step()
        dut.io.req.ready.expect(true.B)
      }
    }
  }

  it should "forward ReadNoSnp and return Compact CHI data" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadNoSnp)
      dut.io.req.bits.addr.poke("h1000".U)
      dut.io.req.bits.size.poke(5.U)
      dut.io.req.bits.srcID.poke(3.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(7.U)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.downReq.valid.expect(true.B)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNoSnp)
      dut.io.downReq.bits.addr.expect("h1000".U)
      dut.io.downReq.bits.txnID.expect((BigInt(1) << (d.txnIdBits - 1)).U)
      dut.clock.step()
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("hdeadbeef".U)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)
      dut.io.upDat.valid.expect(true.B)
      dut.io.upDat.bits.txnID.expect(7.U)
      dut.io.upDat.bits.tgtID.expect(3.U)
      dut.io.upDat.bits.data.expect("hdeadbeef".U)
    }
  }

  it should "complete a WriteNoSnp transaction" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.WriteNoSnpPtl)
      dut.io.req.bits.addr.poke("h2000".U)
      dut.io.req.bits.size.poke(5.U)
      dut.io.req.bits.srcID.poke(3.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(8.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.DBIDResp)
      val writeDBID = dut.io.upRsp.bits.dbID.peek().litValue
      dut.clock.step()

      dut.io.upDatIn.valid.poke(true.B)
      dut.io.upDatIn.bits.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
      dut.io.upDatIn.bits.txnID.poke(writeDBID.U)
      dut.io.upDatIn.bits.dataID.poke(0.U)
      dut.io.upDatIn.bits.data.poke("hcafebabe".U)
      dut.clock.step()
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.valid.expect(true.B)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.WriteNoSnpPtl)
      dut.clock.step()

      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.DBIDResp)
      dut.io.downRsp.bits.srcID.poke(9.U)
      dut.io.downRsp.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downTxDat.valid.expect(true.B)
      dut.io.downTxDat.bits.opcode.expect(DownstreamDataOpcode.NonCopyBackWrData)
      dut.io.downTxDat.bits.tgtID.expect(9.U)
      dut.io.downTxDat.bits.txnID.expect(12.U)
      dut.io.downTxDat.bits.data.expect("hcafebabe".U)
      dut.clock.step()

      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.bits.txnID.expect(8.U)
    }
  }

  it should "pass write byte enables through to the downstream data" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.WriteNoSnpPtl)
      dut.io.req.bits.addr.poke("h2004".U)
      dut.io.req.bits.size.poke(2.U)
      dut.io.req.bits.srcID.poke(3.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(8.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.clock.step() // CompDBIDResp accepted
      dut.io.upDatIn.valid.poke(true.B)
      dut.io.upDatIn.bits.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
      dut.io.upDatIn.bits.dataID.poke(0.U)
      dut.io.upDatIn.bits.data.poke("hcafebabe".U)
      dut.io.upDatIn.bits.byteEnable.poke("h0000000f".U)
      dut.clock.step()
      dut.io.upDatIn.valid.poke(false.B)
      dut.clock.step() // downstream request
      // the combined variant answers CompDBIDResp instead of DBIDResp
      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.downRsp.bits.srcID.poke(9.U)
      dut.io.downRsp.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downTxDat.valid.expect(true.B)
      dut.io.downTxDat.bits.byteEnable.expect("h0000000f".U)
      dut.io.downTxDat.bits.data.expect("hcafebabe".U)
      dut.clock.step()
      // combined completion: no downstream Comp follows
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.bits.respErr.expect(0.U)
    }
  }

  it should "complete the split DBIDResp variant and forward the write error" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.WriteNoSnpFull)
      dut.io.req.bits.addr.poke("h3000".U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(3.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(8.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.clock.step() // CompDBIDResp accepted
      for (beat <- Seq(0, 1)) {
        dut.io.upDatIn.valid.poke(true.B)
        dut.io.upDatIn.bits.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
        dut.io.upDatIn.bits.dataID.poke(beat.U)
        dut.io.upDatIn.bits.data.poke(if (beat == 0) "h1111".U else "h2222".U)
        dut.io.upDatIn.bits.byteEnable.poke("hffffffff".U)
        dut.clock.step()
      }
      dut.io.upDatIn.valid.poke(false.B)
      dut.clock.step() // downstream request
      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.DBIDResp)
      dut.io.downRsp.bits.srcID.poke(9.U)
      dut.io.downRsp.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      // two beats downstream
      dut.io.downTxDat.valid.expect(true.B)
      dut.io.downTxDat.bits.data.expect("h1111".U)
      dut.clock.step()
      dut.io.downTxDat.valid.expect(true.B)
      dut.io.downTxDat.bits.data.expect("h2222".U)
      dut.clock.step()
      // split variant: wait for the Comp and forward its error
      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.downRsp.bits.respErr.poke(CompactChiRespErr.NDERR)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.bits.respErr.expect(CompactChiRespErr.NDERR)
      dut.clock.step()
      dut.io.upRsp.valid.expect(false.B)
    }
  }
}