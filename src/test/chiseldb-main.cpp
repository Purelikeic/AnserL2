#include "VChiselDBHarness.h"
#include "verilated.h"
#include <cstdio>

int main(int argc, char** argv) {
    VerilatedContext context;
    context.commandArgs(argc, argv);
    VChiselDBHarness dut(&context);
    auto cycle = [&] {
        dut.clock = 0; dut.eval(); context.timeInc(1);
        dut.clock = 1; dut.eval(); context.timeInc(1);
    };
    dut.reset = 1; dut.io_valid = 0; dut.io_allow = 0;
    dut.io_delta = 0; dut.io_flags_0 = dut.io_flags_1 = 0;
    for (unsigned i=0;i<4;++i) dut.io_payload[i]=0;
    cycle(); cycle(); dut.reset = 0;
    unsigned expected = 0;
    for (unsigned i=0;i<12;++i) {
        dut.io_valid = i%3 != 0; dut.io_allow = i%4 != 0;
        dut.io_delta = (-int(i)-1)&0xfff;
        dut.io_payload[0] = i; dut.io_payload[1] = 0x12345678;
        dut.io_payload[2] = i^0xabcdef; dut.io_payload[3] = 0xfedcba98;
        dut.io_flags_0 = i&1; dut.io_flags_1 = (i>>1)&1;
        cycle(); expected += dut.io_valid && dut.io_allow;
        if (dut.io_accepted != expected) return 1;
    }
    dut.final();
    std::printf("accepted=%u\n", expected);
    return expected==6 ? 0 : 2;
}
