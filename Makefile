MILL ?= mill
PYTHON ?= python3
BUILD_DIR ?= $(CURDIR)/build
SEEDS ?= 42 7 12345 17 9999
TLTEST_INI ?= $(CURDIR)/l2-test/main/CompactCHI/config/tltest.ini
export TLTEST_INI

.PHONY: compile unit unit-fast unit-focused test verilog lint global-test init tester-foundation deterministic-test random-read-test lower-snoop-test victim-test node-actions-test configured-node-test

compile:
	$(MILL) anserL2.compile

# The unit gate records the exact source digest and serializes Mill test outputs.
unit:
	$(PYTHON) src/test/run-units.py

# Fast development feedback for local prefetch/MainPipe/MSHR/request changes.
unit-fast:
	$(PYTHON) src/test/run-units.py --only fast

# Focused PBOP/top-level feedback, including the real L2CacheSpec seam.
unit-focused:
	$(PYTHON) src/test/run-units.py --only focused

# Full project regression also includes the small Treadle top transaction tests.
test:
	$(PYTHON) src/test/run-units.py --full

verilog:
	$(MILL) anserL2.runMain anserl2.Elaborate --target-dir $(BUILD_DIR)

lint: verilog
	verilator --lint-only --assert --top-module L2Cache -Wno-fatal $(BUILD_DIR)/L2Cache.sv

# Disabled until a full architectural DUT profile and checker are implemented.
global-test:
	$(PYTHON) src/test/run-external.py $(SEEDS)

# Shared host components are verified separately from DUT alignment acceptance.
tester-foundation:
	$(PYTHON) src/test/run-tester-foundation.py

# Initial limited DUT profile; independent board and exact trace/VCD checking.
deterministic-test:
	$(PYTHON) src/test/run-deterministic.py $(SEEDS)

# Limited legal four-identity read profile, separate from final global acceptance.
random-read-test:
	$(PYTHON) src/test/run-deterministic.py --random-read $(SEEDS)

lower-snoop-test:
	$(PYTHON) src/test/run-deterministic.py --lower-snoop $(SEEDS)

# Limited replacement profile with independent victim vectors and Home memory checks.
victim-test:
	$(PYTHON) src/test/run-deterministic.py --victim $(SEEDS)

# Same configuration/node action pipeline, including release/CMO/MMIO.
node-actions-test:
	$(PYTHON) src/test/run-deterministic.py --node-actions $(SEEDS)

configured-node-test:
	$(PYTHON) src/test/run-deterministic.py --configured $(SEEDS)

init:
	git submodule update --init
