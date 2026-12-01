package de.chrisliebaer.salvage;

import org.apache.logging.slf4j.Log4jLoggerFactory;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Checks that slf4j forwards to log4j. Without a binding that matches the slf4j version, slf4j discards all log events.
 */
class Slf4jBindingTest {

	@Test
	void slf4jIsBoundToLog4j() {
		assertInstanceOf(Log4jLoggerFactory.class, LoggerFactory.getILoggerFactory());
	}
}
