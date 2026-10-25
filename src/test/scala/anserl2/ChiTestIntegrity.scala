package anserl2

/** Test-side encoder for the CHI DAT byte parity used by ChiDataIntegrity. */
object ChiTestIntegrity {
  def oddParity(data: BigInt, dataBits: Int = 256): BigInt = {
    require(data >= 0 && data.bitLength <= dataBits)
    (0 until dataBits / 8).foldLeft(BigInt(0)) { (check, byte) =>
      val value = (data >> (byte * 8)) & 0xff
      check | (BigInt((value.bitCount & 1) ^ 1) << byte)
    }
  }
}
