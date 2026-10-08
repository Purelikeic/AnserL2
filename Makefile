MILL ?= mill
PYTHON ?= python3
BUILD_DIR ?= $(CURDIR)/build
SEEDS ?= 42 7 12345 17 9999

.PHONY: compile unit test verilog lint global-test init

compile:
	$(MILL) anserL2.compile

# The unit gate records the exact source digest and serializes Mill test outputs.
unit:
	$(PYTHON) src/test/run-units.py

# Full project regression also includes the small Treadle top transaction tests.
test:
	$(PYTHON) src/test/run-units.py --full

verilog:
	$(MILL) anserL2.runMain anserl2.Elaborate --target-dir $(BUILD_DIR)

lint: verilog
	verilator --lint-only --assert --top-module L2Cache -Wno-fatal $(BUILD_DIR)/L2Cache.sv

# This runner requires passing unit evidence for the same RTL source digest.
global-test:
	$(PYTHON) src/test/run-external.py $(SEEDS)

init:
	git submodule update --init
