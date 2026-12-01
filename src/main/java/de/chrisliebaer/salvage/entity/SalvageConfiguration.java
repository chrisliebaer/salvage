package de.chrisliebaer.salvage.entity;

import com.github.dockerjava.api.command.InspectContainerResponse;
import lombok.extern.log4j.Log4j2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

@Log4j2
public record SalvageConfiguration(String hostname, String ownContainerId, List<SalvageTide> tides, HashMap<String, SalvageCrane> cranes) {
	
	private static final String ENV_HOSTNAME = "MACHINE";
	
	private static final String LABEL_SALVAGE_TIDE_PREFIX = "salvage.tides.";
	private static final String LABEL_SALVAGE_CRANE_PREFIX = "salvage.cranes.";
	
	public static SalvageConfiguration fromContainerInspect(InspectContainerResponse container) {
		var labels = container.getConfig().getLabels();
		
		// load env config
		var hostname = System.getenv(ENV_HOSTNAME);
		if (hostname == null) {
			throw new IllegalArgumentException("tried to construct configuration, but no hostname was specified in environment variable '" + ENV_HOSTNAME + "'");
		}
		
		// index labels
		var tideNames = new HashSet<String>();
		var craneNames = new HashSet<String>();
		for (var key : labels.keySet()) {
			if (key.startsWith(LABEL_SALVAGE_TIDE_PREFIX)) {
				tideNames.add(entityName(key, LABEL_SALVAGE_TIDE_PREFIX));
			} else if (key.startsWith(LABEL_SALVAGE_CRANE_PREFIX)) {
				craneNames.add(entityName(key, LABEL_SALVAGE_CRANE_PREFIX));
			}
		}
		
		// load crane configs
		var cranes = new HashMap<String, SalvageCrane>();
		for (var craneName : craneNames) {
			var crane = SalvageCrane.fromLabels(craneName, LABEL_SALVAGE_CRANE_PREFIX + craneName, labels);
			cranes.put(craneName, crane);
			log.debug("loaded crane {}", crane);
		}
		
		// load tide configs
		var tides = new ArrayList<SalvageTide>();
		for (var tideName : tideNames) {
			var tide = SalvageTide.fromLabels(tideName, LABEL_SALVAGE_TIDE_PREFIX + tideName, labels, cranes);
			tides.add(tide);
			log.debug("loaded tide {}", tide);
		}
		
		if (tides.isEmpty()) {
			throw new IllegalArgumentException("tried to construct configuration, but no tides were specified, expected labels with prefix '" + LABEL_SALVAGE_TIDE_PREFIX + "'");
		}
		
		return new SalvageConfiguration(hostname, container.getId(), tides, cranes);
	}
	
	/**
	 * Extracts the tide or crane name from a label of the form {@code <prefix><name>.<property>}.
	 */
	private static String entityName(String label, String prefix) {
		var nameAndProperty = label.substring(prefix.length());
		var dot = nameAndProperty.indexOf('.');
		if (dot == -1)
			throw new IllegalArgumentException("label '" + label + "' has no property after the name, expected '" + prefix + "<name>.<property>'");
		return nameAndProperty.substring(0, dot);
	}
}
