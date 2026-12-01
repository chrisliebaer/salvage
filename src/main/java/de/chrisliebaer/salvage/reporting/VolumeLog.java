package de.chrisliebaer.salvage.reporting;

import de.chrisliebaer.salvage.entity.SalvageCrane;
import de.chrisliebaer.salvage.entity.SalvageVolume;
import lombok.Getter;

import java.util.ArrayDeque;

public class VolumeLog {

	/**
	 * Number of most recent lines of crane output that the failure report contains.
	 */
	private static final int REPORTED_OUTPUT_LINES = 20;

	@Getter private final SalvageVolume volume;
	@Getter private final SalvageCrane crane;
	private final CaptainHook hook;

	@Getter private final StopWatch stopWatch = new StopWatch();
	@Getter private volatile String message = "Volume backup has never recorded any activity.";

	/**
	 * Most recent lines of crane output, oldest line first.
	 */
	private final ArrayDeque<String> output = new ArrayDeque<>(REPORTED_OUTPUT_LINES);

	@Getter private FinishState state = FinishState.UNKNOWN;

	public VolumeLog(SalvageVolume volume, SalvageCrane crane, CaptainHook hook) {
		this.volume = volume;
		this.crane = crane;
		this.hook = hook;
	}

	/**
	 * Records a single line of crane output.
	 */
	public synchronized void log(String line) {
		message = line;
		if (output.size() == REPORTED_OUTPUT_LINES)
			output.removeFirst();
		output.addLast(line);
	}

	public void start() {
		stopWatch.start();
	}

	public void success() {
		stopWatch.stop();
		if (state != FinishState.UNKNOWN)
			throw new IllegalStateException("Volume state has already been set to '" + state + "'");
		state = FinishState.SUCCESS;

		hook.reportVolumeSuccess(volume, crane, stopWatch.duration());
	}

	public synchronized void failure(String message) {
		stopWatch.stop();
		if (state != FinishState.UNKNOWN)
			throw new IllegalStateException("Volume state has already been set to '" + state + "'");

		state = FinishState.FAILURE;
		this.message = message;

		hook.reportVolumeFailure(volume, crane, failureReport(message), stopWatch.duration());
	}

	public void failure(Throwable e) {
		failure(CauseChain.describe(e));
	}

	/**
	 * Formats the most recent lines of crane output, followed by the given failure.
	 */
	private String failureReport(String failure) {
		if (output.isEmpty())
			return "salvage did not receive any crane output\n\n" + failure;
		var header = output.size() == 1 ? "last line of crane output:\n" : "last " + output.size() + " lines of crane output:\n";
		return header + String.join("\n", output) + "\n\n" + failure;
	}
}
