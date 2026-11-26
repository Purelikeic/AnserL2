MILL ?= mill
PYTHON ?= python3
BUILD_DIR ?= $(CURDIR)/build
TLTEST_INI ?= $(CURDIR)/l2-test/main/CompactCHI/config/cchitest.ini
export TLTEST_INI

# Chisel's cached default firtool is x86_64 on Apple Silicon. Preserve explicit
# user overrides; select the known native version when it is installed locally.
ifeq ($(shell uname -sm),Darwin arm64)
ifneq ($(wildcard $(HOME)/Library/Caches/org.chipsalliance.llvm-firtool/1.149.0/bin/firtool),)
CHISEL_FIRTOOL_PATH ?= $(HOME)/Library/Caches/org.chipsalliance.llvm-firtool/1.149.0/bin
export CHISEL_FIRTOOL_PATH
endif
endif

.PHONY: compile unit unit-fast unit-focused test-integration test clean verilog verilog-chiseldb lint init

clean:
	@echo "Cleaning AnserL2 build outputs"
	@rm -rf $(BUILD_DIR)


compile:
	$(MILL) anserL2.compile

# Full discovered unit test suite. Release gate.
unit:
	$(MILL) anserL2.test

# Explicit daily module allowlist. Counts and timings come from the test report.
unit-fast:
	$(MILL) anserL2.test.testOnly \
		anserl2.MainPipeSpec \
		anserl2.MSHRCtlSpec \
		anserl2.RequestBufferSpec \
		anserl2.RequestArbSpec \
		anserl2.CCHIRXREQSpec \
		anserl2.prefetch.PBestOffsetPrefetchSpec

# Explicit focused allowlist for commit checks; not a full discovered regression.
unit-focused:
	$(MILL) anserL2.test.testOnly \
		anserl2.MainPipeSpec \
		anserl2.MSHRCtlSpec \
		anserl2.RequestBufferSpec \
		anserl2.RequestArbSpec \
		anserl2.CCHIRXREQSpec \
		anserl2.prefetch.PBestOffsetPrefetchSpec \
		anserl2.PrefetchConflictSpec \
		anserl2.PrefetchArbitrationSpec \
		anserl2.CompactChiIdLayoutSpec \
		anserl2.L2CacheSpec \
		anserl2.L2SliceSpec \
		anserl2.EvictSpec \
		anserl2.IndexedTreadleSpec

# Top-level L2Cache/Core protocol suites. Not in unit-focused; counts come from the test report.
test-integration:
	$(MILL) anserL2.test.testOnly anserl2.L2CacheIntegrationSpec anserl2.CoreIntegrationSpec

# Mill unit regression only. Compact CHI node integration is a separate target.
test:
	$(MILL) anserL2.test

# Actual RTL/DPI integration and a coverage-based native acceptance set.
# Scala owns elaboration, C++ owns cycle driving/online scoreboards, and Python
# replays SQLite observations against independent models and real VCD pins.
.PHONY: test-chiseldb native-rtl native-build native-test
NATIVE_THREADS ?= 4
NATIVE_OBJ_DIR ?= $(BUILD_DIR)/native-vcd-obj
NATIVE_OUTPUT ?= $(BUILD_DIR)/native-regression
NATIVE_PROFILES ?= deterministic-read lower-snoop victim node-actions pbop-stream ordered-mmio

test-chiseldb:
	$(PYTHON) -B src/test/test-chiseldb.py

native-rtl:
	@rm -rf $(BUILD_DIR)/native-rtl
	$(MILL) anserL2.test.runMain anserl2.EmitNativeTestTop $(BUILD_DIR)/native-rtl --clog

native-build: native-rtl
	$(MAKE) -C l2-test compactchi-build TRACE_FORMAT=vcd THREADS_BUILD=$(NATIVE_THREADS) \
		DUT_SV=$(BUILD_DIR)/native-rtl/NativeTestTop.sv COMPACTCHI_OBJ_DIR=$(NATIVE_OBJ_DIR)

# Requires a fresh NATIVE_OUTPUT: evidence is never silently overwritten.
native-test: native-build
	$(MAKE) -C l2-test compactchi-chiron-build CHIRON_AUDIT_DIR=$(BUILD_DIR)/chiron-log
	$(PYTHON) -B src/test/test-native.py --binary $(NATIVE_OBJ_DIR)/VL2Cache \
		--audit $(BUILD_DIR)/chiron-log/audit-chiron --output $(NATIVE_OUTPUT) --profiles $(NATIVE_PROFILES)

# Synthetic paired mechanism study; the runner requires a fresh output directory.
.PHONY: pbop-ablation test-native-stats
PBOP_OUTPUT ?= $(BUILD_DIR)/pbop-ablation
PBOP_SEED ?= 42
pbop-ablation:
	$(PYTHON) -B src/test/test-pbop-ablation.py --output $(PBOP_OUTPUT) --seed $(PBOP_SEED) --threads $(NATIVE_THREADS)

test-native-stats:
	$(PYTHON) -B src/test/test-native-mechanism-stats.py

verilog:
	$(MILL) anserL2.runMain anserl2.Elaborate --target-dir $(BUILD_DIR)

verilog-chiseldb:
	$(MILL) anserL2.runMain anserl2.Elaborate --chiseldb --target-dir $(BUILD_DIR)/chiseldb

# Simulation only: retain the views used by the terminal storage checkers.
.PHONY: verilog-debug
verilog-debug:
	$(MILL) anserL2.runMain anserl2.Elaborate --debug-observation --target-dir $(BUILD_DIR)

lint: verilog
	verilator --lint-only --assert --top-module L2Cache -Wno-fatal $(BUILD_DIR)/L2Cache.sv

init:
	git submodule update --init l2-test
