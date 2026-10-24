# Compact CHI serial replay fixture

`compactchi-serial.ini` fixes the testbench topology, read latency (32 cycles), write latency (16 cycles), address ranges and total cycle limit (30000). `compactchi-sameset-actions.txt` issues 16 different tags to one set, then repeats those 16 requests. Each action is AcquireUnique; the window is serial.

The `action-replay` profile accepts every flit without injected RetryAck or random ready stalls. The 30000-cycle limit includes stimulus, drain and two terminal scans: 512 sets × 8 ways for Directory, then DataStorage. It is not a measured latency.

Build the observation-enabled verification RTL before running the C++ checker:

```sh
make verilog-debug
make -C l2-test compactchi-build THREADS_BUILD=4 \
  DUT_SV="$PWD/build/L2Cache.sv" COMPACTCHI_OBJ_DIR="$PWD/build/compactchi-replay-obj"
build/compactchi-replay-obj/VL2Cache 42 build/compactchi-replay action-replay \
  src/test/config/compactchi-sameset-actions.txt - src/test/config/compactchi-serial.ini
```

`make verilog` generates the production default with observation disabled. That RTL is for synthesis/lint, not the terminal Directory/DataStorage checker. `make verilog-debug` enables debug shadows for the checker; it must not be used as a production area estimate.

The host copies the input INI to `<output>/42/cchitest.ini` and actions to `replay-actions.txt` as run evidence. These output copies are disposable; the fixture inputs here remain in source control. Preserve the input fixture and summarized results before removing large build/run caches.
