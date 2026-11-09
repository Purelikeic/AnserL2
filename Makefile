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

.PHONY: compile unit unit-fast unit-focused test-integration test clean verilog verilog-chiseldb lint init

clean:
	@echo "Cleaning AnserL2 build outputs"
	@rm -rf $(BUILD_DIR)


compile:
	$(MILL) anserL2.compile

# Full unit test suite (54 suites / 337 tests). Release gate.
unit:
	$(MILL) anserL2.test

# Fast unit tests: 6 suites / 139 tests (~6 min). Daily development.
unit-fast:
	$(MILL) anserL2.test.testOnly \
		anserl2.MainPipeSpec \
		anserl2.MSHRCtlSpec \
		anserl2.RequestBufferSpec \
		anserl2.RequestArbSpec \
		anserl2.CCHIRXREQSpec \
		anserl2.prefetch.PBestOffsetPrefetchSpec

# Focused unit tests: 13 suites / 163 tests (~17 min). Commit gate.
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

# Top-level L2Cache integration tests (2 suites / 23 tests). Not in unit-focused.
test-integration:
	$(MILL) anserL2.test.testOnly anserl2.L2CacheIntegrationSpec anserl2.CoreIntegrationSpec

# Mill unit regression only. Compact CHI node integration is a separate target.
test:
	$(MILL) anserL2.test

# Direct C++ Compact CHI integration test (disabled: native target removed).
# compactchi-test: verilog-debug
# 	$(MAKE) -C l2-test compactchi-test THREADS_BUILD=4 \
# 		DUT_SV=$(BUILD_DIR)/L2Cache.sv \
# 		COMPACTCHI_OBJ_DIR=$(BUILD_DIR)/compactchi-obj \
# 		COMPACTCHI_SEEDS=$(DEFAULT_TEST_SEEDS) \
# 		COMPACTCHI_CONFIG=$(CURDIR)/l2-test/main/CompactCHI/config/cchitest.ini \
# 		COMPACTCHI_OUTPUT_DIR=$(BUILD_DIR)/compactchi-run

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
	git submodule update --init
