package me.skaffy.physics;

/**
 * Tuning for {@link SoftBody}: a lattice of point masses linked by springs that keeps its shape
 * instead of puddling, so a squishy block wobbles and squashes rather than behaving like a rock.
 */
public final class SoftBodyConfig {
	/** Node spacing in blocks when a lattice is carved out of a shape. */
	public static final double SPACING = 0.5;
	/** Lattice nodes per axis, so a tall pillar does not spawn thousands of points. */
	public static final int MAX_AXIS = 6;
	/** Node cap for one soft body. */
	public static final int MAX_NODES = 216;
	/** Spring cap for one soft body. */
	public static final int MAX_SPRINGS = 2400;
	/** Constraint passes per step. */
	public static final int ITERATIONS = 4;
	/** Structural spring strength; shear and bend are absolute strengths. */
	public static final double STIFFNESS = 0.8;
	/** Diagonal springs, which stop the lattice shearing into a parallelogram. */
	public static final double SHEAR = 0.5;
	/** Springs across a gap, which keep the lattice from folding in on itself. */
	public static final double BEND = 0.3;
	/** How hard each step pulls nodes back toward the shape they were built with. */
	public static final double SHAPE_MEMORY = 0.05;
	/** Velocity kept per step. Spring corrections feed velocity, so this is the jiggle decay. */
	public static final double DAMPING = 0.85;
	/** Tangential velocity kept when sliding along terrain or a body. */
	public static final double SURFACE_FRICTION = 0.75;
	/** Normal velocity kept after a contact, so a blob bounces a little instead of dead-thud. */
	public static final double BOUNCE = 0.25;
	/** Node contact radius as a fraction of spacing, so the surface rests on top of geometry. */
	public static final double NODE_RADIUS = 0.3;
	/** Clearance added to every contact correction so a node is never left touching solid geometry. */
	public static final double CONTACT_SKIN = 0.001;
	/**
	 * Largest correction one spring may make in one pass, as a fraction of spacing. Spring corrections
	 * become velocity, so the cap plus the one-cell-per-step speed limit is what keeps a squashed blob
	 * from pumping itself apart.
	 */
	public static final double MAX_CORRECTION = 0.35;
	/** Speed cap in blocks per second. */
	public static final double MAX_SPEED = 40.0;
	/** Node mass for a lattice point carved out of a normal-density block. */
	public static final double NODE_MASS = 0.5;

	private SoftBodyConfig() {
	}
}
