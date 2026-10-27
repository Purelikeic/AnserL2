/** *************************************************************************************
  * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
  * Copyright (c) 2020-2021 Peng Cheng Laboratory
  *
  * XiangShan is licensed under Mulan PSL v2.
  * You can use this software according to the terms and conditions of the Mulan PSL v2.
  * You may obtain a copy of Mulan PSL v2 at:
  * http://license.coscl.org.cn/MulanPSL2
  *
  * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
  * EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
  * MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE, AND NONINFRINGEMENT.
  * *************************************************************************************
  *
  * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/chi/Message.scala.
  * The diplomacy/config types are replaced by the local ChiParams boundary;
  * CHI message fields and optional E.b fields are retained.
  */

package anserl2.chi

import anserl2.{ChiParams, CacheParams}
import chisel3._
import chisel3.util._

object Issue {
  val B = "B"
  val C = "C"
  val Eb = "E.b"
}

object CHIChannel {
  val TXREQ = "b001".U(3.W)
  val TXRSP = "b010".U(3.W)
  val TXDAT = "b100".U(3.W)
}

object CHICohStates {
  val width = 3
  def I = "b000".U(width.W)
  def SC = "b001".U(width.W)
  def UC = "b010".U(width.W)
  def UD = "b010".U(width.W)
  def SD = "b011".U(width.W)
  def PassDirty = "b100".U(width.W)
  def setPD(state: UInt, pd: Bool = true.B): UInt = state | Mux(pd, PassDirty, 0.U)
  def I_PD = setPD(I)
  def SC_PD = setPD(SC)
  def UC_PD = setPD(UC)
  def UD_PD = setPD(UD)
  def SD_PD = setPD(SD)
}

class CHICohStateTrans(val resp: () => UInt)
class CHICohStateTransSet(val channel: () => UInt, val opcode: UInt, val set: Seq[CHICohStateTrans])
class CHICohStateFwdedTrans(val resp: () => UInt, val fwdState: () => UInt)
class CHICohStateFwdedTransSet(val channel: () => UInt, val opcode: UInt, val set: Seq[CHICohStateFwdedTrans])

object CHICohStateTrans {
  import CHICohStates._
  val CopyBackWrData_I = new CHICohStateTrans(() => I)
  val CopyBackWrData_UC = new CHICohStateTrans(() => UC)
  val CopyBackWrData_SC = new CHICohStateTrans(() => SC)
  val CopyBackWrData_UD_PD = new CHICohStateTrans(() => UD_PD)
  val CopyBackWrData_SD_PD = new CHICohStateTrans(() => SD_PD)
  val CompData_I = new CHICohStateTrans(() => I)
  val CompData_UC = new CHICohStateTrans(() => UC)
  val CompData_SC = new CHICohStateTrans(() => SC)
  val CompData_UD_PD = new CHICohStateTrans(() => UD_PD)
  val CompData_SD_PD = new CHICohStateTrans(() => SD_PD)
  val DataSepResp_I = new CHICohStateTrans(() => I)
  val DataSepResp_UC = new CHICohStateTrans(() => UC)
  val DataSepResp_SC = new CHICohStateTrans(() => SC)
  val DataSepResp_UD_PD = new CHICohStateTrans(() => UD_PD)
  val RespSepData_I = new CHICohStateTrans(() => I)
  val RespSepData_UC = new CHICohStateTrans(() => UC)
  val RespSepData_SC = new CHICohStateTrans(() => SC)
  val RespSepData_UD_PD = new CHICohStateTrans(() => UD_PD)
  val SnpResp_I = new CHICohStateTrans(() => I)
  val SnpResp_SC = new CHICohStateTrans(() => SC)
  val SnpResp_UC = new CHICohStateTrans(() => UC)
  val SnpResp_UD = new CHICohStateTrans(() => UD)
  val SnpResp_SD = new CHICohStateTrans(() => SD)
  val SnpRespData_I = new CHICohStateTrans(() => I)
  val SnpRespData_UC_UD = new CHICohStateTrans(() => UC)
  val SnpRespData_SC = new CHICohStateTrans(() => SC)
  val SnpRespData_SD = new CHICohStateTrans(() => SD)
  val SnpRespData_I_PD = new CHICohStateTrans(() => I_PD)
  val SnpRespData_UC_PD = new CHICohStateTrans(() => UC_PD)
  val SnpRespData_SC_PD = new CHICohStateTrans(() => SC_PD)
  val SnpRespDataPtl_I_PD = new CHICohStateTrans(() => I_PD)
  val SnpRespDataPtl_UD = new CHICohStateTrans(() => UD)
}

object CHICohStateFwdedTrans {
  import CHICohStates._
  val SnpResp_I_Fwded_I = new CHICohStateFwdedTrans(() => I, () => I)
  val SnpResp_I_Fwded_SC = new CHICohStateFwdedTrans(() => I, () => SC)
  val SnpResp_I_Fwded_UC = new CHICohStateFwdedTrans(() => I, () => UC)
  val SnpResp_I_Fwded_UD_PD = new CHICohStateFwdedTrans(() => I, () => UD_PD)
  val SnpResp_I_Fwded_SD_PD = new CHICohStateFwdedTrans(() => I, () => SD_PD)
  val SnpResp_SC_Fwded_I = new CHICohStateFwdedTrans(() => SC, () => I)
  val SnpResp_SC_Fwded_SC = new CHICohStateFwdedTrans(() => SC, () => SC)
  val SnpResp_SC_Fwded_SD_PD = new CHICohStateFwdedTrans(() => SC, () => SD_PD)
  val SnpResp_UC_UD_Fwded_I = new CHICohStateFwdedTrans(() => UC, () => I)
  val SnpResp_SD_Fwded_I = new CHICohStateFwdedTrans(() => SD, () => I)
  val SnpResp_SD_Fwded_SC = new CHICohStateFwdedTrans(() => SD, () => SC)
  val SnpRespData_I_Fwded_SC = new CHICohStateFwdedTrans(() => I, () => SC)
  val SnpRespData_I_Fwded_SD_PD = new CHICohStateFwdedTrans(() => I, () => SD_PD)
  val SnpRespData_SC_Fwded_SC = new CHICohStateFwdedTrans(() => SC, () => SC)
  val SnpRespData_SC_Fwded_SD_PD = new CHICohStateFwdedTrans(() => SC, () => SD_PD)
  val SnpRespData_SD_Fwded_SC = new CHICohStateFwdedTrans(() => SD, () => SC)
  val SnpRespData_I_PD_Fwded_I = new CHICohStateFwdedTrans(() => I_PD, () => I)
  val SnpRespData_I_PD_Fwded_SC = new CHICohStateFwdedTrans(() => I_PD, () => SC)
  val SnpRespData_SC_PD_Fwded_I = new CHICohStateFwdedTrans(() => SC_PD, () => I)
  val SnpRespData_SC_PD_Fwded_SC = new CHICohStateFwdedTrans(() => SC_PD, () => SC)
}

object CHICohStateTransSet {
  import CHICohStateTrans._
  def isValid(set: CHICohStateTransSet, channel: UInt, opcode: UInt, resp: UInt): Bool =
    channel =/= set.channel() || opcode =/= set.opcode || VecInit(set.set.map(_.resp() === resp)).asUInt.orR
  def ofCopyBackWrData(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXDAT, opcode,
    Seq(CopyBackWrData_I, CopyBackWrData_UC, CopyBackWrData_SC, CopyBackWrData_UD_PD, CopyBackWrData_SD_PD))
  def ofCompData(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXDAT, opcode,
    Seq(CompData_I, CompData_UC, CompData_SC, CompData_UD_PD, CompData_SD_PD))
  def ofDataSepResp(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXDAT, opcode,
    Seq(DataSepResp_I, DataSepResp_UC, DataSepResp_SC, DataSepResp_UD_PD))
  def ofRespSepData(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXRSP, opcode,
    Seq(RespSepData_I, RespSepData_UC, RespSepData_SC, RespSepData_UD_PD))
  def ofSnpResp(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXRSP, opcode,
    Seq(SnpResp_I, SnpResp_SC, SnpResp_UC, SnpResp_UD, SnpResp_SD))
  def ofSnpRespData(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXDAT, opcode,
    Seq(SnpRespData_I, SnpRespData_UC_UD, SnpRespData_SC, SnpRespData_SD,
      SnpRespData_I_PD, SnpRespData_UC_PD, SnpRespData_SC_PD))
  def ofSnpRespDataPtl(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXDAT, opcode,
    Seq(SnpRespDataPtl_I_PD, SnpRespDataPtl_UD))
  def ofNonCopyBackWrData(opcode: UInt) = new CHICohStateTransSet(() => CHIChannel.TXDAT, opcode, Seq(new CHICohStateTrans(() => 0.U)))
  def ofNCBWrDataCompAck(opcode: UInt) = ofNonCopyBackWrData(opcode)
  def ofWriteDataCancel(opcode: UInt) = ofNonCopyBackWrData(opcode)
}

object CHICohStateFwdedTransSet {
  import CHICohStateFwdedTrans._
  def isValid(set: CHICohStateFwdedTransSet, channel: UInt, opcode: UInt, resp: UInt, fwdState: UInt): Bool =
    channel =/= set.channel() || opcode =/= set.opcode ||
      VecInit(set.set.map(t => t.resp() === resp && t.fwdState() === fwdState)).asUInt.orR
  def ofSnpRespFwded(opcode: UInt) = new CHICohStateFwdedTransSet(() => CHIChannel.TXRSP, opcode,
    Seq(SnpResp_I_Fwded_I, SnpResp_I_Fwded_SC, SnpResp_I_Fwded_UC, SnpResp_I_Fwded_UD_PD,
      SnpResp_I_Fwded_SD_PD, SnpResp_SC_Fwded_I, SnpResp_SC_Fwded_SC, SnpResp_SC_Fwded_SD_PD,
      SnpResp_UC_UD_Fwded_I, SnpResp_SD_Fwded_I, SnpResp_SD_Fwded_SC))
  def ofSnpRespDataFwded(opcode: UInt) = new CHICohStateFwdedTransSet(() => CHIChannel.TXDAT, opcode,
    Seq(SnpRespData_I_Fwded_SC, SnpRespData_I_Fwded_SD_PD, SnpRespData_SC_Fwded_SC,
      SnpRespData_SC_Fwded_SD_PD, SnpRespData_SD_Fwded_SC, SnpRespData_I_PD_Fwded_I,
      SnpRespData_I_PD_Fwded_SC, SnpRespData_SC_PD_Fwded_I, SnpRespData_SC_PD_Fwded_SC))
}

object OrderEncodings {
  val width = 2
  def None = "b00".U(width.W)
  def RequestAccepted = "b01".U(width.W)
  def RequestOrder = "b10".U(width.W)
  def OWO = RequestOrder
  def EndpointOrder = "b11".U(width.W)
  def isRequestOrder(order: UInt): Bool = order >= RequestOrder
}

object RespErrEncodings {
  val width = 2
  def OK = "b00".U(width.W)
  def EXOK = "b01".U(width.W)
  def DERR = "b10".U(width.W)
  def NDERR = "b11".U(width.W)
}

trait HasCHIMsgParameters {
  val d: ChiParams
  val issue = Issue.Eb
  def after(x: String, y: String): Boolean = x.compareTo(y) >= 0
  def B_FIELD[T <: Data](x: T): T = x
  def C_FIELD[T <: Data](x: T): Option[T] = Some(x)
  def Eb_FIELD[T <: Data](x: T): T = x
  def enableNS = false.B
  def QOS_WIDTH = 4
  def NODEID_WIDTH = d.nodeIdBits
  def TGTID_WIDTH = d.nodeIdBits
  def SRCID_WIDTH = d.nodeIdBits
  def TXNID_WIDTH = d.txnIdBits
  def LPID_WITH_PADDING_WIDTH = 8
  def LPID_WIDTH = 5
  def RETURNNID_WIDTH = d.nodeIdBits
  def RETURNTXNID_WIDTH = d.txnIdBits
  def STASHNID_WIDTH = d.nodeIdBits
  def STASHLPID_WIDTH = 5
  def TAGOP_WIDTH = 2
  def REQ_OPCODE_WIDTH = d.reqOpcodeBits
  def RSP_OPCODE_WIDTH = d.rspOpcodeBits
  def SNP_OPCODE_WIDTH = d.snpOpcodeBits
  def DAT_OPCODE_WIDTH = d.datOpcodeBits
  def OPCODE_WIDTH = math.max(REQ_OPCODE_WIDTH, math.max(RSP_OPCODE_WIDTH, math.max(SNP_OPCODE_WIDTH, DAT_OPCODE_WIDTH)))
  def ADDR_WIDTH = d.addrBits
  def SNP_ADDR_WIDTH = d.addrBits - 3
  def SIZE_WIDTH = 3
  def PCRDTYPE_WIDTH = 4
  def MEMATTR_WIDTH = 4
  def ORDER_WIDTH = 2
  def VMIDEXT_WIDTH = 8
  def FWDNID_WIDTH = d.nodeIdBits
  def FWDTXNID_WIDTH = d.txnIdBits
  def HOMENID_WIDTH = d.nodeIdBits
  def DBID_WIDTH = d.dbidBits
  def RESPERR_WIDTH = d.respErrBits
  def RESP_WIDTH = d.respBits
  def FWDSTATE_WIDTH = d.respBits
  def DATAPULL_WIDTH = 3
  def DATASOURCE_WIDTH = 4
  def CCID_WIDTH = 2
  def DATAID_WIDTH = d.dataIdBits
  def DATA_WIDTH = d.dataBits
  def BE_WIDTH = d.byteEnableBits
  def DATACHECK_WIDTH = d.dataCheckBits
  def POISON_WIDTH = d.poisonBits
  def TAG_WIDTH = d.dataBits / 32
  def TAG_UPDATE_WIDTH = d.dataBits / 128
  def REQ_RSVDC_WIDTH = 4
  def DAT_RSVDC_WIDTH = 4
  def CBUSY_WIDTH = 3
  def MPAM_WIDTH = 11
  def dataCheckMethod: Int = d.dataCheck.map(_.toLowerCase).getOrElse("none") match {
    case "oddparity" => 1
    case "secded" => 2
    case _ => 0
  }
  def enableDataCheck = dataCheckMethod != 0
  def enablePoison = d.enablePoison
}

class MemAttr extends Bundle {
  val allocate = Bool()
  val cacheable = Bool()
  val device = Bool()
  val ewa = Bool()
}
object MemAttr {
  def apply(allocate: Bool, cacheable: Bool, device: Bool, ewa: Bool): MemAttr = {
    val x = Wire(new MemAttr)
    x.allocate := allocate; x.cacheable := cacheable; x.device := device; x.ewa := ewa; x
  }
  def apply(): MemAttr = apply(false.B, false.B, false.B, false.B)
}

class MPAM extends Bundle {
  val perfMonGroup = UInt(1.W)
  val partID = UInt(9.W)
  val mpamNS = Bool()
}
object MPAM {
  def apply(perfMonGroup: UInt, partID: UInt, mpamNS: Bool): MPAM = {
    val x = Wire(new MPAM)
    x.perfMonGroup := perfMonGroup; x.partID := partID; x.mpamNS := mpamNS; x
  }
  def apply(mpamNS: Bool): MPAM = apply(0.U, 0.U, mpamNS)
}

abstract class CHIBundle(val d: ChiParams) extends Bundle with HasCHIMsgParameters

class CHIREQ(d: ChiParams) extends CHIBundle(d) {
  val qos = UInt(QOS_WIDTH.W)
  val tgtID = UInt(TGTID_WIDTH.W)
  val srcID = UInt(SRCID_WIDTH.W)
  val txnID = UInt(TXNID_WIDTH.W)
  val returnNID = UInt(RETURNNID_WIDTH.W)
  val stashNIDValid = Bool()
  val returnTxnID = UInt(RETURNTXNID_WIDTH.W)
  val opcode = UInt(REQ_OPCODE_WIDTH.W)
  val size = UInt(SIZE_WIDTH.W)
  val addr = UInt(ADDR_WIDTH.W)
  val ns = Bool()
  val likelyshared = Bool()
  def likelyShared = likelyshared
  val allowRetry = Bool()
  val order = UInt(ORDER_WIDTH.W)
  val pCrdType = UInt(PCRDTYPE_WIDTH.W)
  val memAttr = new MemAttr
  val snpAttr = Bool()
  val lpIDWithPadding = UInt(LPID_WITH_PADDING_WIDTH.W)
  val snoopMe = Bool()
  val expCompAck = Bool()
  val tagOp = UInt(TAGOP_WIDTH.W)
  val traceTag = Bool()
  val mpam = new MPAM
  val rsvdc = UInt(REQ_RSVDC_WIDTH.W)
}

class CHISNP(d: ChiParams) extends CHIBundle(d) {
  val qos = UInt(QOS_WIDTH.W)
  val srcID = UInt(SRCID_WIDTH.W)
  val txnID = UInt(TXNID_WIDTH.W)
  val fwdNID = UInt(FWDNID_WIDTH.W)
  val fwdTxnID = UInt(FWDTXNID_WIDTH.W)
  val opcode = UInt(SNP_OPCODE_WIDTH.W)
  val addr = UInt(SNP_ADDR_WIDTH.W)
  val ns = Bool()
  val doNotGoToSD = Bool()
  val retToSrc = Bool()
  val traceTag = Bool()
  val mpam = new MPAM
}

class CHIDAT(d: ChiParams) extends CHIBundle(d) {
  val qos = UInt(QOS_WIDTH.W)
  val tgtID = UInt(TGTID_WIDTH.W)
  val srcID = UInt(SRCID_WIDTH.W)
  val txnID = UInt(TXNID_WIDTH.W)
  val homeNID = UInt(HOMENID_WIDTH.W)
  val opcode = UInt(DAT_OPCODE_WIDTH.W)
  val respErr = UInt(RESPERR_WIDTH.W)
  val resp = UInt(RESP_WIDTH.W)
  val dataSource = UInt(DATASOURCE_WIDTH.W)
  def fwdState = dataSource(FWDSTATE_WIDTH - 1, 0)
  def dataPull = dataSource(DATAPULL_WIDTH - 1, 0)
  def setFwdState(x: UInt): Unit = dataSource := x
  val cBusy = UInt(CBUSY_WIDTH.W)
  val dbID = UInt(DBID_WIDTH.W)
  val ccID = UInt(CCID_WIDTH.W)
  val dataID = UInt(DATAID_WIDTH.W)
  val tagOp = UInt(TAGOP_WIDTH.W)
  val tag = UInt(TAG_WIDTH.W)
  val tu = UInt(TAG_UPDATE_WIDTH.W)
  val traceTag = Bool()
  val rsvdc = UInt(DAT_RSVDC_WIDTH.W)
  val be = UInt(BE_WIDTH.W)
  def byteEnable = be
  val data = UInt(DATA_WIDTH.W)
  val dataCheck = UInt(DATACHECK_WIDTH.W)
  val poison = UInt(POISON_WIDTH.W)
}

class CHIRSP(d: ChiParams) extends CHIBundle(d) {
  val qos = UInt(QOS_WIDTH.W)
  val tgtID = UInt(TGTID_WIDTH.W)
  val srcID = UInt(SRCID_WIDTH.W)
  val txnID = UInt(TXNID_WIDTH.W)
  val opcode = UInt(RSP_OPCODE_WIDTH.W)
  val respErr = UInt(RESPERR_WIDTH.W)
  val resp = UInt(RESP_WIDTH.W)
  val fwdState = UInt(FWDSTATE_WIDTH.W)
  def dataPull = fwdState
  val cBusy = UInt(CBUSY_WIDTH.W)
  val dbID = UInt(DBID_WIDTH.W)
  val pCrdType = UInt(PCRDTYPE_WIDTH.W)
  val tagOp = UInt(TAGOP_WIDTH.W)
  val traceTag = Bool()
}
