"""Tiny ordinary-least-squares fit (stdlib only). Used once we have need history."""


def fit(xs, ys):
    n = len(xs)
    if n < 2:
        raise ValueError("need >= 2 points")
    mx = sum(xs) / n
    my = sum(ys) / n
    denom = sum((x - mx) ** 2 for x in xs)
    if denom == 0:
        raise ValueError("degenerate x")
    slope = sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / denom
    intercept = my - slope * mx
    return (slope, intercept)


def predict(model, x) -> float:
    slope, intercept = model
    return slope * x + intercept
