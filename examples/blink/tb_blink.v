`timescale 1ns/1ps

module tb_blink;
    reg        clk = 0;
    reg        rst_n = 0;
    reg        ap_start = 0;
    wire       ap_done;
    wire       ap_idle;
    reg  [7:0] tick = 0;
    wire [7:0] ap_return;

    always #20 clk = ~clk; // 25 MHz (40 ns period)

    blink_led dut (
        .clk(clk),
        .rst_n(rst_n),
        .ap_start(ap_start),
        .ap_done(ap_done),
        .ap_idle(ap_idle),
        .tick(tick),
        .ap_return(ap_return)
    );

    task run_vec;
        input [7:0] in_tick;
        input [7:0] expected;
        begin
            @(posedge clk);
            tick <= in_tick;
            ap_start <= 1'b1;
            @(posedge clk);
            ap_start <= 1'b0;
            wait (ap_done == 1'b1);
            @(posedge clk);
            if (ap_return !== expected) begin
                $display("FAIL: tick=%0d -> got 3'b%03b (0x%02h), expected 3'b%03b (0x%02h)",
                         in_tick, ap_return[2:0], ap_return, expected[2:0], expected);
                $finish(1);
            end else begin
                $display("PASS: tick=%0d -> rgb=3'b%03b", in_tick, ap_return[2:0]);
            end
        end
    endtask

    initial begin
        rst_n = 0;
        repeat (3) @(posedge clk);
        rst_n = 1;
        repeat (2) @(posedge clk);

        run_vec(8'd0, 8'd1); // Red
        run_vec(8'd1, 8'd2); // Green
        run_vec(8'd2, 8'd4); // Blue
        run_vec(8'd3, 8'd0); // Off
        run_vec(8'd4, 8'd1); // Red (wraps)
        run_vec(8'd7, 8'd0); // Off

        $display("ALL TESTS PASSED");
        $finish;
    end
endmodule
