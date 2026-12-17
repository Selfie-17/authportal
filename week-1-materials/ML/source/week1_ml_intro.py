import csv
import os


def load_dataset(csv_path):
    xs, ys = [], []
    with open(csv_path, newline="", encoding="utf-8") as f:
        reader = csv.DictReader(f)
        for row in reader:
            xs.append(float(row["hours_studied"]))
            ys.append(float(row["exam_score"]))
    if not xs:
        raise ValueError("Dataset is empty.")
    return xs, ys


def train_linear_regression(xs, ys):
    mean_x = sum(xs) / len(xs)
    mean_y = sum(ys) / len(ys)
    num = sum((x - mean_x) * (y - mean_y) for x, y in zip(xs, ys))
    den = sum((x - mean_x) ** 2 for x in xs)
    if den == 0:
        raise ValueError("Zero variance in feature values.")
    slope = num / den
    intercept = mean_y - slope * mean_x
    return slope, intercept


def mean_squared_error(xs, ys, slope, intercept):
    preds = [slope * x + intercept for x in xs]
    return sum((p - y) ** 2 for p, y in zip(preds, ys)) / len(ys)


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    xs, ys = load_dataset(os.path.join(here, "sample_dataset.csv"))

    # 75% train, 25% test split
    split = int(len(xs) * 0.75)
    x_train, y_train = xs[:split], ys[:split]
    x_test, y_test = xs[split:], ys[split:]

    slope, intercept = train_linear_regression(x_train, y_train)
    train_mse = mean_squared_error(x_train, y_train, slope, intercept)
    test_mse = mean_squared_error(x_test, y_test, slope, intercept)

    print(f"Loaded {len(xs)} samples (train={len(x_train)}, test={len(x_test)})")
    print(f"Learned model: score = {slope:.4f} * hours + {intercept:.4f}")
    print(f"Train MSE: {train_mse:.4f}")
    print(f"Test  MSE: {test_mse:.4f}")
    for x, y in zip(x_test, y_test):
        pred = slope * x + intercept
        print(f"Test sample hours={x:.1f} -> actual={y:.1f}, predicted={pred:.2f}")


if __name__ == "__main__":
    main()
