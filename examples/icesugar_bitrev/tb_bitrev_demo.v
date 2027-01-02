`timescale 1ns/1ps

module tb_bitrev_demo;
    reg        clk = 0;
    reg        rst_n = 0;
    reg        ap_start = 0;
    wire       ap_done;
    wire       ap_idle;
    reg  [7:0] x = 0;
    reg  [7:0] mask = 0;
    wire [7:0] ap_return;

    always #20 clk = ~clk; // 25 MHz (40 ns period)

    bitrev_xor dut (
        .clk(clk),
        .rst_n(rst_n),
        .ap_start(ap_start),
        .ap_done(ap_done),
        .ap_idle(ap_idle),
        .x(x),
        .mask(mask),
        .ap_return(ap_return)
    );

    task run_vec;
        input [7:0] in_x;
        input [7:0] in_mask;
        input [7:0] expected;
        begin
            @(posedge clk);
            x <= in_x;
            mask <= in_mask;
            ap_start <= 1'b1;
            @(posedge clk);
            ap_start <= 1'b0;
            wait (ap_done == 1'b1);
            @(posedge clk);
            if (ap_return !== expected) begin
                $display("FAIL: x=0x%02h mask=0x%02h -> got 0x%02h, expected 0x%02h",
                         in_x, in_mask, ap_return, expected);
                $finish(1);
            end else begin
                $display("PASS: x=0x%02h mask=0x%02h -> 0x%02h",
                         in_x, in_mask, ap_return);
            end
        end
    endtask

    initial begin
        rst_n = 0;
        repeat (3) @(posedge clk);
        rst_n = 1;
        repeat (2) @(posedge clk);

        // bitrev(0x81) = 0x81, 0x81 ^ 0x00 = 0x81
        run_vec(8'h81, 8'h00, 8'h81);
        // bitrev(0x01) = 0x80, 0x80 ^ 0xFF = 0x7F
        run_vec(8'h01, 8'hFF, 8'h7F);
        // bitrev(0xA5) = 0xA5, 0xA5 ^ 0x5A = 0xFF
        run_vec(8'hA5, 8'h5A, 8'hFF);
        // bitrev(0x12) = 0x48, 0x48 ^ 0x0F = 0x47
        run_vec(8'h12, 8'h0F, 8'h47);

        $display("ALL TESTS PASSED");
        $finish;
    end
endmodule
