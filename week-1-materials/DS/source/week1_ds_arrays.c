#include <stdio.h>

#define MAX_CAPACITY 50

void print_array(const int arr[], int size) {
    printf("[");
    for (int i = 0; i < size; i++) {
        printf("%d%s", arr[i], (i + 1 < size) ? ", " : "");
    }
    printf("]\n");
}

int insert_at(int arr[], int *size, int index, int value) {
    if (*size >= MAX_CAPACITY || index < 0 || index > *size) {
        return 0;
    }
    for (int i = *size; i > index; i--) {
        arr[i] = arr[i - 1];
    }
    arr[index] = value;
    (*size)++;
    return 1;
}

int delete_at(int arr[], int *size, int index, int *removed) {
    if (*size <= 0 || index < 0 || index >= *size) {
        return 0;
    }
    *removed = arr[index];
    for (int i = index; i < *size - 1; i++) {
        arr[i] = arr[i + 1];
    }
    (*size)--;
    return 1;
}

int main(void) {
    int arr[MAX_CAPACITY] = {10, 20, 30, 40, 50};
    int size = 5;

    printf("Initial array (size=%d): ", size);
    print_array(arr, size);

    if (insert_at(arr, &size, 2, 25)) {
        printf("After inserting 25 at index 2 (size=%d): ", size);
        print_array(arr, size);
    } else {
        fprintf(stderr, "Error: Insertion failed.\n");
    }

    int removed = 0;
    if (delete_at(arr, &size, 4, &removed)) {
        printf("Deleted %d from index 4 (size=%d): ", removed, size);
        print_array(arr, size);
    } else {
        fprintf(stderr, "Error: Deletion failed.\n");
    }

    if (!insert_at(arr, &size, 99, 100)) {
        printf("Boundary check passed: invalid index 99 rejected.\n");
    }
    return 0;
}
