package de.chrisliebaer.salvage.entity;

import com.cronutils.model.Cron;
import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.model.time.ExecutionTime;
import com.cronutils.parser.CronParser;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * A tide defines a common set of volumes that will be backed up at the same time. This allows salvage to minimize container downtime by shutting down containers only
 * once and backup the entire application. It also allows to coordinate backups on a system level, rather than a compose project level.
 *
 * @param name              Name of the tide.
 * @param crane             Crane that will be used to back up the tide.
 * @param groupingMode      Grouping controls how the volumes of this tide are grouped. The volumes of each group will be backed up at the same time.
 * @param cron              Cron expression that defines the time when this tide will be executed.
 * @param maxConcurrent     Maximum number of backups that will be executed at the same time, regardless of crane capacities.
 * @param reportingUrlStore Stores URLs for backup reporting for this particular tide.
 */
public record SalvageTide(String name, SalvageCrane crane, GroupingMode groupingMode, Cron cron, int maxConcurrent, ReportingUrlStore reportingUrlStore) {
	
	private static final CronParser UNIX_CRONTAB_PARSER = new CronParser(CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX));
	
	/**
	 * Controlls granularity of backup operations
	 */
	public enum GroupingMode {
		/**
		 * Backup each volume individually, even if that means stopping the same container twitce.
		 */
		INDIVIDUAL,
		/**
		 * Divide affected containers into groups with no dependencies on same volume and backup them individually. Minimizes total downtime but ignores dependencies
		 * between linked services. Meaning that an application and it's database might be backed up separately, leaking to more downtime.
		 */
		SMART,
		/**
		 * Same as smart, but don't split backup sets of compose projects. Sacrifices uptime of single compose services but reduces downtime of entire compose project.
		 */
		PROJECT;
		
		public static GroupingMode fromString(String value) {
			return switch (value) {
				case "individual" -> INDIVIDUAL;
				case "smart" -> SMART;
				case "project" -> PROJECT;
				default -> throw new IllegalArgumentException("unknown grouping mode '" + value + "', allowed values are [individual, smart, project]");
			};
		}
	}
	
	private static final String LABEL_TIDE_CRON_SUFFIX = ".cron";
	private static final String LABEL_TIDE_GROUPING_SUFFIX = ".grouping";
	private static final String LABEL_TIDE_CRANE_SUFFIX = ".crane";
	private static final String LABEL_TIDE_MAX_CONCURRENT_SUFFIX = ".maxConcurrent";
	
	public ZonedDateTime nextExecution(ZonedDateTime now) {
		return ExecutionTime.forCron(cron).nextExecution(now).orElseThrow(() -> new IllegalStateException("tide '" + name + "' has no next execution time"));
	}
	
	public static SalvageTide fromLabels(String name, String prefix, Map<String, String> labels, HashMap<String, SalvageCrane> cranes) {
		var cronLabel = prefix + LABEL_TIDE_CRON_SUFFIX;
		var cronExpression = labels.get(cronLabel);
		if (cronExpression == null)
			throw new IllegalArgumentException("tried to construct tide '" + name + "', but no cron expression was found in label '" + cronLabel + "'");
		Cron cron;
		try {
			cron = UNIX_CRONTAB_PARSER.parse(cronExpression).validate();
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("tried to construct tide '" + name + "', but label '" + cronLabel + "' has invalid cron expression '" + cronExpression + "'", e);
		}
		
		var craneLabel = prefix + LABEL_TIDE_CRANE_SUFFIX;
		var craneName = labels.get(craneLabel);
		if (craneName == null)
			throw new IllegalArgumentException("tried to construct tide '" + name + "', but no crane was specified in label '" + craneLabel + "'");
		
		var crane = cranes.get(craneName);
		if (crane == null)
			throw new IllegalArgumentException("tried to construct tide '" + name + "', but crane '" + craneName + "' in label '" + craneLabel + "' is not known, known cranes are "
					+ new TreeSet<>(cranes.keySet()));
		
		var groupingLabel = prefix + LABEL_TIDE_GROUPING_SUFFIX;
		var grouping = labels.get(groupingLabel);
		if (grouping == null)
			throw new IllegalArgumentException("tried to construct tide '" + name + "', but no grouping mode was specified in label '" + groupingLabel + "'");
		GroupingMode groupingMode;
		try {
			groupingMode = GroupingMode.fromString(grouping);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("tried to construct tide '" + name + "', but label '" + groupingLabel + "' is invalid", e);
		}
		
		int maxConcurrent = Integer.MAX_VALUE;
		var maxConcurrentLabel = prefix + LABEL_TIDE_MAX_CONCURRENT_SUFFIX;
		var maxConcurrentValue = labels.get(maxConcurrentLabel);
		if (maxConcurrentValue != null) {
			try {
				maxConcurrent = Integer.parseInt(maxConcurrentValue);
			} catch (NumberFormatException e) {
				throw new IllegalArgumentException("tried to construct tide '" + name + "', but label '" + maxConcurrentLabel + "' has value '" + maxConcurrentValue
						+ "', which is not an integer", e);
			}
			if (maxConcurrent < 1)
				throw new IllegalArgumentException("tried to construct tide '" + name + "', but label '" + maxConcurrentLabel + "' has value '" + maxConcurrentValue
						+ "', which is less than 1");
		}
		
		var reportingUrlStore = ReportingUrlStore.fromEnv(labels, prefix + ".report");
		
		return new SalvageTide(name, crane, groupingMode, cron, maxConcurrent, reportingUrlStore);
	}
	
	/**
	 * Contains only the name of {@link #crane()}, since the configuration of each crane is logged separately.
	 */
	@Override
	public String toString() {
		return "SalvageTide[name=" + name + ", crane=" + crane.name() + ", groupingMode=" + groupingMode + ", cron=" + cron.asString() + ", maxConcurrent=" + maxConcurrent
				+ ", reportingUrlStore=" + reportingUrlStore + "]";
	}
}
