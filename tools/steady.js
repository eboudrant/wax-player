// The time of day in ms, by a clock that nobody sets meanwhile: a step of a pretend server takes as long as it says.
const steady = () => performance.timeOrigin + performance.now();

module.exports = { steady };
