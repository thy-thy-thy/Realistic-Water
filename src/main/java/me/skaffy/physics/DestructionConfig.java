package me.skaffy.physics;

/**
 * Tuning for impact damage. Thresholds are closing speeds in block units per second, so
 * a block resting on the ground never accumulates damage from the weight it supports.
 */
public final class DestructionConfig {
	/** Closing speed at which a struck cell starts to sink in. */
	public static final double DENT_THRESHOLD = 2.0;
	/** Closing speed at which a struck cell starts accumulating breakage. */
	public static final double DAMAGE_THRESHOLD = 5.0;
	/** Deepest a single cell can be dented, in block units. */
	public static final double DENT_DEPTH_MAX = 0.12;
	/** Chance that a broken cell also throws off loose debris. */
	public static final double DEBRIS_CHANCE = 0.3;
	/** Fraction of the closing speed turned into dent depth. */
	public static final double DENT_PER_SPEED = 0.012;
	/** Cap on the dent depth added by one hit. */
	public static final double DENT_PER_HIT_MAX = 0.05;

	private DestructionConfig() {
	}
}
