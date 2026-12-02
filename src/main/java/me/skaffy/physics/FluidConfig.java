package me.skaffy.physics;

/**
 * Tuning for the particle fluid in {@link FluidParticles}. Units are blocks and seconds, so the
 * numbers line up with the rest of the physics world ({@code dt = 0.05 / PhysicsWorld substeps}).
 */
public final class FluidConfig {
	/** Distance between particles when the fluid is at rest. */
	public static final double SPACING = 0.4;
	/** Interaction radius: particles closer than this push each other apart. */
	public static final double RADIUS = 0.9;
	/** Ceiling on live particles. Splash spawning stops once it is reached. */
	public static final int MAX_PARTICLES = 1200;
	/** Neighbour pairs stored per step; the grid rarely comes close to this. */
	public static final int MAX_PAIRS = 20000;
	/** How hard the fluid resists being compressed. It never pulls particles together. */
	public static final double STIFFNESS = 400.0;
	/** Short-range repulsion that keeps particles from stacking on top of each other. */
	public static final double NEAR_STIFFNESS = 2.0;
	/** Velocity smoothing between neighbours: linear part, then quadratic part. */
	public static final double VISCOSITY_LINEAR = 0.2;
	public static final double VISCOSITY_QUADRATIC = 0.05;
	/** Fraction of velocity kept after a step. */
	public static final double DAMPING = 0.98;
	/** Momentum one particle carries when it kicks a rigid body. */
	public static final double PARTICLE_MASS = 0.5;
	/**
	 * Most a single pressure pair may move a particle in one step. The fluid is stepped once per game
	 * tick, so this cap is what keeps a fast-moving pile from being shoved through a wall.
	 */
	public static final double MAX_PUSH = 0.02;
	/** Particles are dropped after this many seconds so splashes do not linger forever. */
	public static final double LIFETIME = 12.0;
	/** Speed a rigid body needs before an impact inside water throws particles. */
	public static final double SPLASH_SPEED = 3.0;
	/** Particles thrown per unit of impact speed. */
	public static final double SPLASH_PER_SPEED = 2.5;
	/** Most particles from a single impact. */
	public static final int SPLASH_MAX = 24;

	private FluidConfig() {
	}
}
