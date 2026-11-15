package ru.framework2d.logic.classes;

/**
 * Cavalry class (plans/logics-plan.md).
 *
 * A cavalry attack that destroys three enemies resets that same cavalry unit's
 * movement state and gives it one movement-only follow-up turn. The next action
 * for that unit must not attack; after that movement it may attack again. The
 * bonus belongs to the acting cavalry only, not to friendly units.
 *
 * A long charge can carry the cavalry past the boundary of the desk. While it has
 * engaged nobody (no contact since it last acted) that exit is not a loss: the
 * unit waits for the pieces to stop like a Minigun exit and returns to the free
 * spot nearest to the place where it left the battlefield, spending no durability
 * and without ending the turn of the player it belongs to. Once it has contacted
 * somebody, an exit is treated as it is for every other class.
 */
public class Cavalry extends UnitClass {

	public final static String SHORT_CLASS_NAME = "cavalry";

	@Override
	public String getShortClassName() {
		return SHORT_CLASS_NAME;
	}

	public Cavalry() {
		killsForBonusTurn.value = 3;
		adjacencyRange.value = 0;
		hitsToDestroy.value = 1;
	}
}
