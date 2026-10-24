MILL ?= mill
PYTHON ?= python3
BUILD_DIR ?= $(CURDIR)/build
SEEDS ?= 42 7 12345 17 9999
STRESS_CYCLES ?= 20000
STRESS_INI ?= $(CURDIR)/l2-test/main/CompactCHI/config/stress.ini
TLTEST_INI ?= $(CURDIR)/l2-test/main/CompactCHI/config/cchitest.ini
DEFAULT_TEST_SEEDS ?= $(SEEDS)
RANDOM_ACTIONS_INI ?= $(CURDIR)/l2-test/main/CompactCHI/config/random-actions.ini
export TLTEST_INI

# Chisel's cached default firtool is x86_64 on Apple Silicon. Preserve explicit
# user overrides; select the known native version when it is installed locally.
ifeq ($(shell uname -sm),Darwin arm64)
ifneq ($(wildcard $(HOME)/Library/Caches/org.chipsalliance.llvm-firtool/1.149.0/bin/firtool),)
CHISEL_FIRTOOL_PATH ?= $(HOME)/Library/Caches/org.chipsalliance.llvm-firtool/1.149.0/bin
export CHISEL_FIRTOOL_PATH
endif
endif

.PHONY: compile unit unit-fast unit-focused test clean compactchi-test verilog lint global-test init tester-foundation deterministic-test random-read-test lower-snoop-test victim-test node-actions-test configured-node-test default-node-test

clean:
	@echo "Cleaning AnserL2 build outputs"
	@rm -rf $(BUILD_DIR)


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

# Mill unit regression only. Compact CHI node integration is a separate target.
test:
	$(MILL) anserL2.test

# Direct C++ Compact CHI integration test; no Python post-processing.
compactchi-test: verilog-debug
	$(MAKE) -C l2-test compactchi-test THREADS_BUILD=4 \
		DUT_SV=$(BUILD_DIR)/L2Cache.sv \
		COMPACTCHI_OBJ_DIR=$(BUILD_DIR)/compactchi-obj \
		COMPACTCHI_SEEDS=$(DEFAULT_TEST_SEEDS) \
		COMPACTCHI_CONFIG=$(CURDIR)/l2-test/main/CompactCHI/config/cchitest.ini \
		COMPACTCHI_OUTPUT_DIR=$(BUILD_DIR)/compactchi-run

# Default topology: one L1D/TL-C, one L1I/TL-UL, one PTW/TL-UL and one MMIO node.
default-node-test: compactchi-test

verilog:
	$(MILL) anserL2.runMain anserl2.Elaborate --target-dir $(BUILD_DIR)

# Simulation only: retain the views used by the terminal storage checkers.
.PHONY: verilog-debug
verilog-debug:
	$(MILL) anserL2.runMain anserl2.Elaborate --debug-observation --target-dir $(BUILD_DIR)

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

.PHONY: random-actions-test
random-actions-test: TLTEST_INI = $(RANDOM_ACTIONS_INI)
random-actions-test:
	$(PYTHON) src/test/run-deterministic.py --random-actions $(SEEDS)

.PHONY: pbop-stream-test
# Fixed unique first-access ReadOnce qualification; separate from full acceptance.
pbop-stream-test:
	$(PYTHON) src/test/run-pbop-stream.py

.PHONY: verification-test
# One supported-profile result: endpoints, boundaries, sustained pressure and drain.
verification-test:
	$(PYTHON) src/test/run-verification.py --seeds $(SEEDS) --stress-cycles $(STRESS_CYCLES) --stress-config "$(STRESS_INI)"

init:
	git submodule update --init
