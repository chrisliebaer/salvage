package de.chrisliebaer.salvage.reporting;

import org.apache.commons.lang3.exception.ExceptionUtils;

import java.util.stream.Collectors;

/**
 * Formats exceptions for failure reports.
 */
final class CauseChain {

	private CauseChain() {}

	/**
	 * Formats the message of the given exception and the messages of all its causes, one exception per line. An exception without message is formatted as its class
	 * name.
	 */
	static String describe(Throwable e) {
		return ExceptionUtils.getThrowableList(e).stream()
				.map(CauseChain::describeSingle)
				.collect(Collectors.joining("\ncaused by: "));
	}

	private static String describeSingle(Throwable e) {
		var message = e.getMessage();
		if (message == null || message.isBlank())
			return e.getClass().getName();
		return message;
	}
}
