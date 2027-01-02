CMINI_JAR = ../../target/cmini.jar
SRC       = blink.c
VERILOG   = blink.v
LPF       = blink.lpf
JSON      = blink.json
CONFIG    = blink.config
BIT       = blink.bit
SVF       = blink.svf
TOP       = icesugar_pro_top

# Docker toolchain configuration (following /Users/peter/workspace/icesugar-pro/src/blink/Makefile)
# Override with another image if needed, e.g.:
#   make DOCKER_IMAGE=ghcr.io/hdl/containers/nextpnr-ecp5:latest bit
# Set USE_DOCKER=0 to run local yosys/nextpnr-ecp5/ecppack directly.
DOCKER_IMAGE ?= quantrpeter/ice40:latest
USE_DOCKER   ?= 1

ifeq ($(USE_DOCKER),1)
DOCKER_RUN = docker run --rm -v $(CURDIR):/workspace -w /workspace $(DOCKER_IMAGE)
else
DOCKER_RUN =
endif

ICELINK_DIR = $(shell df | grep iCELink | awk '{print $$NF}')

.PHONY: all verilog sim bit docker-build docker-fpga flash prog clean info help

all: sim bit

verilog: $(VERILOG)

$(VERILOG) $(LPF): $(SRC) $(CMINI_JAR)
	java -jar $(CMINI_JAR) --hls --icesugar --top blink_led $(SRC) $(VERILOG)

sim: $(VERILOG) tb_blink.v
	iverilog -o tb_blink.vvp $(VERILOG) tb_blink.v
	vvp tb_blink.vvp

bit: $(BIT)

$(JSON): $(VERILOG)
	$(DOCKER_RUN) yosys -q -p "read_verilog $(VERILOG); synth_ecp5 -top $(TOP) -json $(JSON)"

$(CONFIG): $(JSON) $(LPF)
	$(DOCKER_RUN) nextpnr-ecp5 --25k --package CABGA256 --speed 6 --json $(JSON) --lpf $(LPF) --textcfg $(CONFIG)

$(BIT): $(CONFIG)
	$(DOCKER_RUN) ecppack --svf $(SVF) $(CONFIG) $(BIT)

docker-build: sim docker-fpga

docker-fpga: $(VERILOG) $(LPF)
	@echo "Building FPGA bitstream in Docker container ($(DOCKER_IMAGE))..."
	docker run --rm -v $(CURDIR):/workspace -w /workspace $(DOCKER_IMAGE) \
		make USE_DOCKER=0 -o $(VERILOG) -o $(LPF) $(BIT)

flash: $(BIT)
	@echo "Programming FPGA..."
	@if [ -n "$(ICELINK_DIR)" ] && [ -d "$(ICELINK_DIR)" ]; then \
		cp $(BIT) "$(ICELINK_DIR)"; \
	else \
		echo "iCELink not found - trying icesprog..."; \
		icesprog $(BIT); \
	fi
	@echo "Programming complete!"

prog: $(BIT)
	@echo "Programming FPGA..."
	@if [ -d '$(ICELINK_DIR)' ]; \
        then \
            cp $? $(ICELINK_DIR); \
        else \
            echo "iCELink not found - trying iceprog..."; \
            $(ICEPROG) $<; \
    fi
	@echo "Programming complete!"

clean:
	rm -f $(VERILOG) $(LPF) $(JSON) $(CONFIG) $(BIT) $(SVF) tb_blink.vvp

info:
	@echo "====================================="
	@echo "Project Configuration:"
	@echo "  TOP:           $(TOP)"
	@echo "  BIT:           $(BIT)"
	@echo "  USE_DOCKER:    $(USE_DOCKER)"
	@echo "  DOCKER_IMAGE:  $(DOCKER_IMAGE)"
	@echo "  ICELINK_DIR:   $(ICELINK_DIR)"
	@echo "====================================="

help:
	@echo "Available targets:"
	@echo "  make                - Run simulation and build bitstream (via Docker)"
	@echo "  make verilog        - Compile C to Verilog and LPF"
	@echo "  make sim            - Simulate with iverilog/vvp"
	@echo "  make bit            - Build ECP5 bitstream (uses Docker when USE_DOCKER=1)"
	@echo "  make docker-build   - Run simulation and build bitstream in one Docker container"
	@echo "  make docker-fpga    - Build bitstream in one Docker container"
	@echo "  make flash / prog   - Copy bitstream to iCELink (or fallback to icesprog)"
	@echo "  make info           - Display project configuration"
	@echo "  make clean          - Remove build artifacts"
	@echo ""
	@echo "Options:"
	@echo "  make DOCKER_IMAGE=<image> bit   - Use a specific Docker image"
	@echo "  make USE_DOCKER=0 bit           - Use local FPGA toolchain"
