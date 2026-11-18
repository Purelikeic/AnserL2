package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Enum}

/** Selected TileLink C-channel fields at the upstream release boundary.
  *
  * This is not the full TLBundleC. It keeps the opcode, param, size, source,
  * address, data and corrupt fields needed by the supported Release and
  * ReleaseData subset; user and echo are outside this cut. The data width is
  * fixed to a 256-bit beat so one 64-byte line is two beats, and the address
  * width is capped at the existing request interface's 64-bit container;
  * the shared address mapping still checks the Compact CHI address width.
  */
class TlUpstreamCReq(c: CompactChiParams, sourceBits: Int, addressBits: Int) extends Bundle {
  require(c.dataBits == 256)
  require(sourceBits >= 1)
  require(addressBits >= 6 && addressBits <= 64)

  val opcode = UInt(3.W)
  val param = UInt(3.W)
  val size = UInt(3.W)
  val source = UInt(sourceBits.W)
  val address = UInt(addressBits.W)
  val data = UInt(c.dataBits.W)
  val corrupt = Bool()
}

/** Release boundary from selected TileLink C fields onto the clean-evict and
  * writeback request seams.
  *
  * A clean Release is forwarded combinationally to evictReq while idle. Its
  * metadata follows the legal fields even when c.valid is low, so the evict
  * table can derive ready from it, and c.ready is then evictReq.ready. A
  * ReleaseData line is buffered one beat at a time: the first beat allocates
  * this module's single line buffer, and only an identical second beat fills
  * it. After the second beat, wbReq presents the stored header once. DataID 0
  * and DataID 1 follow on later cycles, each held until wbDatIn.ready. This
  * module therefore never bypasses a wbReq handshake and never accepts another
  * C message while a line is pending.
  *
  * Only unique dirty ReleaseData (param TtoN) is supported. The pass-dirty
  * BtoN and TtoB semantics are not invented here. A second beat that does not
  * match the first beat's full header stays unconsumed and raises unsupported,
  * preserving the first beat. A supported in-flight message merely blocked by
  * this port's state is not called unsupported. CHI data permission and the
  * ReleaseAck are downstream responsibilities; this boundary only orders the
  * stored header and data beats into TlWriteBackOne.
  */
class TlUpstreamCPort(c: CompactChiParams, sourceBits: Int = 6, addressBits: Int = 48) extends Module {
  require(c.dataBits == 256)
  require(sourceBits >= 1)
  require(addressBits >= 6 && addressBits <= 64)

  private val params = c
  val io = IO(new Bundle {
    val c = Flipped(Decoupled(new TlUpstreamCReq(params, sourceBits, addressBits)))
    val evictReq = Decoupled(new TlEvictTxnReq(sourceBits))
    val wbReq = Decoupled(new TlWriteBackTxnReq(sourceBits))
    val wbDatIn = Decoupled(new TlCopyBackBufIn(params))
    /** c.valid with a message this boundary cannot accept in the current state. */
    val unsupported = Output(Bool())
  })

  // TileLink C permission values. TtoN is the unique dirty release accepted by
  // this cut; BtoN is accepted only for a clean Release.
  private val ttoN = 1.U
  private val btoN = 2.U

  private val idle :: collectingSecond :: waitingForHeader :: sendingData0 :: sendingData1 :: Nil = Enum(5)
  val state = RegInit(idle)

  // One complete line buffer: fixed header fields plus the two 256-bit beats.
  val headerOpcode = Reg(UInt(3.W))
  val headerParam = Reg(UInt(3.W))
  val headerSize = Reg(UInt(3.W))
  val headerSource = Reg(UInt(sourceBits.W))
  val headerAddress = Reg(UInt(addressBits.W))
  val headerCorrupt = Reg(Bool())
  val beat0 = Reg(UInt(c.dataBits.W))
  val beat1 = Reg(UInt(c.dataBits.W))

  // The existing mappings own the opcode and line-address checks. The Release
  // boundary reuses evictRequest, while ReleaseData uses the release check and
  // the same line-address check.
  val release = TlCompactChiMap.release(c, io.c.bits.opcode)
  val line = TlCompactChiMap.lineAddr(c, io.c.bits.address.pad(64))
  val evict = TlCompactChiMap.evictRequest(c, io.c.bits.opcode, io.c.bits.address.pad(64))

  val cleanLegal = io.c.bits.opcode === TlCompactChiMap.C.Release.U &&
    (io.c.bits.param === ttoN || io.c.bits.param === btoN) &&
    io.c.bits.size === 6.U &&
    !io.c.bits.corrupt &&
    evict.supported

  val releaseDataLegal = io.c.bits.opcode === TlCompactChiMap.C.ReleaseData.U &&
    io.c.bits.param === ttoN &&
    io.c.bits.size === 6.U &&
    !io.c.bits.corrupt &&
    release.supported && release.carriesData && line.supported

  val secondMatches = io.c.bits.opcode === headerOpcode &&
    io.c.bits.param === headerParam &&
    io.c.bits.size === headerSize &&
    io.c.bits.source === headerSource &&
    io.c.bits.address === headerAddress &&
    io.c.bits.corrupt === headerCorrupt

  val isIdle = state === idle
  val isCollecting = state === collectingSecond
  val isHeader = state === waitingForHeader
  val isData0 = state === sendingData0
  val isData1 = state === sendingData1

  // A clean Release is ready only while idle and while the evict seam can take
  // it. A first ReleaseData beat needs only this module's empty line buffer.
  // The second ReleaseData beat must match the stored header exactly.
  io.c.ready := Mux(
    isIdle,
    Mux(cleanLegal, io.evictReq.ready, releaseDataLegal),
    Mux(isCollecting, secondMatches, false.B)
  )

  // The clean issue is valid only in the idle state. Its presented fields
  // follow cleanLegal rather than c.valid so the downstream table sees stable
  // legal metadata while c.valid is low, matching the A-boundary behaviour.
  io.evictReq.valid := isIdle && io.c.valid && cleanLegal
  io.evictReq.bits.source := Mux(cleanLegal, io.c.bits.source, 0.U)
  io.evictReq.bits.cOpcode := Mux(cleanLegal, io.c.bits.opcode, 0.U)
  io.evictReq.bits.addr := Mux(cleanLegal, io.c.bits.address.pad(64), 0.U)

  // The writeback header is offered only after both beats are registered and
  // only until its single handshake. Its fields come from the stored header,
  // never from the live C input.
  io.wbReq.valid := isHeader
  io.wbReq.bits.source := Mux(isHeader, headerSource, 0.U)
  io.wbReq.bits.cOpcode := Mux(isHeader, headerOpcode, 0.U)
  io.wbReq.bits.addr := Mux(isHeader, headerAddress.pad(64), 0.U)

  // The data beats start one cycle after the header handshake. They are held
  // under backpressure and each carries its own saved 256-bit pattern.
  io.wbDatIn.valid := isData0 || isData1
  io.wbDatIn.bits.dataId := Mux(isData1, 1.U, 0.U)
  io.wbDatIn.bits.data := Mux(isData0, beat0, Mux(isData1, beat1, 0.U))

  // Idle rejects everything outside the supported subset. Collecting accepts
  // only a matching continuation; a mismatch or corrupt second beat is
  // diagnosed without consuming it. While a complete line owns the buffer,
  // c.ready is low but an interleaved message is not called unsupported.
  io.unsupported := io.c.valid &&
    ((isIdle && !(cleanLegal || releaseDataLegal)) || (isCollecting && !secondMatches))

  when(isIdle) {
    when(io.c.fire) {
      when(releaseDataLegal) {
        headerOpcode := io.c.bits.opcode
        headerParam := io.c.bits.param
        headerSize := io.c.bits.size
        headerSource := io.c.bits.source
        headerAddress := io.c.bits.address
        headerCorrupt := io.c.bits.corrupt
        beat0 := io.c.bits.data
        state := collectingSecond
      }
    }
  }

  when(isCollecting) {
    when(io.c.fire) {
      beat1 := io.c.bits.data
      state := waitingForHeader
    }
  }

  when(isHeader) {
    when(io.wbReq.fire) {
      state := sendingData0
    }
  }

  when(isData0) {
    when(io.wbDatIn.fire) {
      state := sendingData1
    }
  }

  when(isData1) {
    when(io.wbDatIn.fire) {
      state := idle
    }
  }
}
